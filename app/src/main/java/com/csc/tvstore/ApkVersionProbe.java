package com.csc.tvstore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * 只靠 HTTP Range 读 APK 的“尾部和清单字节”，读出包名 / versionName / versionCode。
 *
 * 为什么不在网盘页直接读整包：一个包 20~40MB，电视盒子上为了显示“远程版本”先下整包太浪费。
 * APK 是 zip，版本信息全在 AndroidManifest.xml 里；只要拿到
 *   1) 末尾的 EOCD（找中央目录）
 *   2) 中央目录里 AndroidManifest.xml 这条记录（压缩大小、偏移）
 *   3) 该条目对应的一小段压缩数据
 * 就能解出清单，通常只要 30~60KB。
 *
 * 纯 Java，不依赖 Android，便于在桌面 JVM 上直接测试。
 */
public final class ApkVersionProbe {

    /** 读取远端字节：区间是闭区间。实现方要用 HTTP Range，别整包读。 */
    public interface RangeSource {
        long length() throws IOException;

        byte[] read(long start, long endInclusive) throws IOException;
    }

    public static final class Info {
        public final String packageName;
        public final String versionName;
        public final long versionCode;

        Info(String packageName, String versionName, long versionCode) {
            this.packageName = packageName == null ? "" : packageName;
            this.versionName = versionName == null ? "" : versionName;
            this.versionCode = versionCode;
        }

        @Override
        public String toString() {
            return packageName + " / " + versionName + " (" + versionCode + ")";
        }
    }

    private static final int EOCD_SIG = 0x06054b50;
    private static final int CD_SIG = 0x02014b50;
    private static final int LFH_SIG = 0x04034b50;
    private static final int CHUNK_STRING_POOL = 0x0001;
    private static final int CHUNK_START_ELEMENT = 0x0102;
    private static final int TYPE_STRING = 0x03;
    private static final int TYPE_INT_DEC = 0x10;
    private static final int TYPE_INT_HEX = 0x11;
    /** EOCD 最长 22 字节 + 最长 65535 字节注释，留一点余量 */
    private static final int TAIL_SIZE = 65535 + 22 + 16;

    private ApkVersionProbe() {
    }

    public static Info probe(RangeSource source) throws IOException {
        long length = source.length();
        if (length <= 0) {
            throw new IOException("文件长度未知");
        }
        long tailStart = Math.max(0, length - TAIL_SIZE);
        byte[] tail = source.read(tailStart, length - 1);

        int eocd = findEocd(tail);
        if (eocd < 0) {
            throw new IOException("不是有效的 APK（找不到 zip 目录尾巴）");
        }
        int cdSize = readInt(tail, eocd + 12);
        int cdOffset = readInt(tail, eocd + 16);
        if (cdSize <= 0 || cdOffset < 0 || cdSize > 8 * 1024 * 1024) {
            throw new IOException("zip 中央目录异常");
        }
        byte[] cd = source.read(cdOffset, (long) cdOffset + cdSize - 1);

        int pos = 0;
        int nameLen;
        int extraLen;
        int commentLen;
        int method = -1;
        long compressedSize = -1;
        long localHeader = -1;
        while (pos + 46 <= cd.length && readInt(cd, pos) == CD_SIG) {
            method = readShort(cd, pos + 10);
            compressedSize = readInt(cd, pos + 20) & 0xFFFFFFFFL;
            nameLen = readShort(cd, pos + 28);
            extraLen = readShort(cd, pos + 30);
            commentLen = readShort(cd, pos + 32);
            localHeader = readInt(cd, pos + 42) & 0xFFFFFFFFL;
            String name = new String(cd, pos + 46, nameLen, "UTF-8");
            if ("AndroidManifest.xml".equals(name)) {
                break;
            }
            pos += 46 + nameLen + extraLen + commentLen;
            method = -1;
        }
        if (method < 0 || compressedSize <= 0 || localHeader < 0) {
            throw new IOException("APK 里没有 AndroidManifest.xml");
        }

        byte[] localHeaderBytes = source.read(localHeader, localHeader + 29);
        if (readInt(localHeaderBytes, 0) != LFH_SIG) {
            throw new IOException("zip 本地头损坏");
        }
        int localNameLen = readShort(localHeaderBytes, 26);
        int localExtraLen = readShort(localHeaderBytes, 28);
        long dataStart = localHeader + 30 + localNameLen + localExtraLen;
        byte[] raw = source.read(dataStart, dataStart + compressedSize - 1);

        byte[] manifest;
        if (method == 0) {
            manifest = raw;
        } else if (method == 8) {
            manifest = inflate(raw, (int) Math.min(Integer.MAX_VALUE, compressedSize * 8L + 4096));
        } else {
            throw new IOException("不支持的压缩方式：" + method);
        }
        return parseManifest(manifest);
    }

    // ---------------------------------------------------------------- zip 辅助

    private static int findEocd(byte[] tail) {
        for (int i = tail.length - 22; i >= 0; i--) {
            if (readInt(tail, i) == EOCD_SIG) {
                return i;
            }
        }
        return -1;
    }

    private static byte[] inflate(byte[] compressed, int hint) throws IOException {
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(compressed);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, hint));
            byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        break;
                    }
                }
                out.write(buffer, 0, n);
                if (out.size() > 8 * 1024 * 1024) {
                    break;
                }
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new IOException("清单解压失败：" + e.getMessage());
        } finally {
            inflater.end();
        }
    }

    // ------------------------------------------------------- 二进制 AndroidManifest

    private static Info parseManifest(byte[] data) throws IOException {
        if (data.length < 8 || readShort(data, 0) != 0x0003) {
            throw new IOException("清单不是二进制 XML");
        }
        String[] pool = new String[0];
        int pos = readShort(data, 2);
        int end = Math.min(data.length, readInt(data, 4));
        int guard = 0;
        while (pos + 8 <= end && guard++ < 4096) {
            int type = readShort(data, pos);
            int headerSize = readShort(data, pos + 2);
            int chunkSize = readInt(data, pos + 4);
            if (chunkSize <= 0) {
                break;
            }
            if (type == CHUNK_STRING_POOL) {
                pool = parseStringPool(data, pos);
            } else if (type == CHUNK_START_ELEMENT) {
                Info info = parseStartElement(data, pos, pool);
                if (info != null) {
                    return info;
                }
            }
            pos += chunkSize;
            if (headerSize > chunkSize) {
                break;
            }
        }
        throw new IOException("清单里没有 <manifest> 版本信息");
    }

    private static Info parseStartElement(byte[] data, int chunk, String[] pool) {
        int headerSize = readShort(data, chunk + 2);
        int nameIndex = readInt(data, chunk + 20);
        String element = stringAt(pool, nameIndex);
        if (!"manifest".equals(element)) {
            return null;
        }
        int attrStart = readShort(data, chunk + 24);
        int attrSize = readShort(data, chunk + 26);
        int attrCount = readShort(data, chunk + 28);
        if (attrSize <= 0) {
            attrSize = 20;
        }
        String pkg = "";
        String versionName = "";
        long versionCode = 0;
        int base = chunk + headerSize + attrStart;
        for (int i = 0; i < attrCount; i++) {
            int attr = base + i * attrSize;
            if (attr + attrSize > data.length) {
                break;
            }
            int rawValue = readInt(data, attr + 8);
            int dataType = data[attr + 15] & 0xFF;
            int valueData = readInt(data, attr + 16);
            String attrName = stringAt(pool, readInt(data, attr + 4));
            if (attrName == null) {
                continue;
            }
            if ("package".equals(attrName)) {
                pkg = rawValue >= 0 ? stringAt(pool, rawValue) : stringAt(pool, valueData);
            } else if ("versionName".equals(attrName)) {
                versionName = rawValue >= 0 ? stringAt(pool, rawValue) : stringAt(pool, valueData);
            } else if ("versionCode".equals(attrName)) {
                if (dataType == TYPE_INT_DEC || dataType == TYPE_INT_HEX) {
                    versionCode = valueData & 0xFFFFFFFFL;
                } else if (dataType == TYPE_STRING) {
                    versionCode = parseLong(stringAt(pool, valueData));
                }
            }
        }
        if (pkg == null) {
            pkg = "";
        }
        if (versionName == null) {
            versionName = "";
        }
        return new Info(pkg, versionName, versionCode);
    }

    private static String[] parseStringPool(byte[] data, int chunk) {
        int headerSize = readShort(data, chunk + 2);
        int count = readInt(data, chunk + 8);
        int flags = readInt(data, chunk + 16);
        int stringsStart = readInt(data, chunk + 20);
        if (count <= 0 || count > 200000) {
            return new String[0];
        }
        boolean utf8 = (flags & 0x100) != 0;
        String[] out = new String[count];
        int offsetsAt = chunk + headerSize;
        int base = chunk + stringsStart;
        for (int i = 0; i < count; i++) {
            int at = base + readInt(data, offsetsAt + i * 4);
            if (at <= 0 || at >= data.length) {
                out[i] = "";
                continue;
            }
            if (utf8) {
                // UTF-8：先是 UTF-16 长度（跳过），再是 UTF-8 字节长度
                int p = at;
                int n = data[p] & 0xFF;
                p += (n & 0x80) != 0 ? 2 : 1;
                n = data[p] & 0xFF;
                if ((n & 0x80) != 0) {
                    n = ((n & 0x7F) << 8) | (data[p + 1] & 0xFF);
                    p += 2;
                } else {
                    p += 1;
                }
                out[i] = new String(data, p, Math.min(n, data.length - p), java.nio.charset.StandardCharsets.UTF_8);
            } else {
                int p = at;
                int n = readShort(data, p);
                if ((n & 0x8000) != 0) {
                    n = ((n & 0x7FFF) << 16) | readShort(data, p + 2);
                    p += 4;
                } else {
                    p += 2;
                }
                n *= 2;
                out[i] = new String(data, p, Math.min(n, data.length - p), java.nio.charset.StandardCharsets.UTF_16LE);
            }
        }
        return out;
    }

    private static String stringAt(String[] pool, int index) {
        if (index < 0 || index >= pool.length) {
            return null;
        }
        return pool[index];
    }

    // ---------------------------------------------------------------- 小工具

    private static int readInt(byte[] b, int off) {
        if (off < 0 || off + 4 > b.length) {
            return 0;
        }
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private static int readShort(byte[] b, int off) {
        if (off < 0 || off + 2 > b.length) {
            return 0;
        }
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value == null ? "" : value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}