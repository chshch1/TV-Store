package com.csc.tvstore;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 已安装应用列表适配器，支持多选。 */
public class AppAdapter extends BaseAdapter {

    private final LayoutInflater inflater;
    private final Context context;
    private final List<InstalledApp> items = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();
    /** packageName → 云端状态文案 / 颜色（由 AppListActivity 计算后灌进来）。 */
    private final Map<String, String> cloudTexts = new HashMap<>();
    private final Map<String, Integer> cloudColors = new HashMap<>();
    /** packageName → 云端版本号（单独版本角标显示）。 */
    private final Map<String, String> cloudVersions = new HashMap<>();

    public AppAdapter(Context context) {
        this.context = context;
        this.inflater = LayoutInflater.from(context);
    }

    public void submit(List<InstalledApp> data, boolean keepSelection) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        // 按备份状态分区排序：0 待更新 → 1 云端更新 → 2 无备份 → 3 已同步 → 4 无法比较；
        // List.sort 稳定，同状态内保留原次序。
        Collections.sort(items, (a, b) -> Integer.compare(a.cloudRank, b.cloudRank));
        if (!keepSelection) {
            selected.clear();
        }
        notifyDataSetChanged();
    }

    public void setCloudInfo(Map<String, String> texts, Map<String, Integer> colors) {
        setCloudInfo(texts, colors, null);
    }

    public void setCloudInfo(Map<String, String> texts, Map<String, Integer> colors,
                             Map<String, String> versions) {
        cloudTexts.clear();
        cloudColors.clear();
        cloudVersions.clear();
        if (texts != null) {
            cloudTexts.putAll(texts);
        }
        if (colors != null) {
            cloudColors.putAll(colors);
        }
        if (versions != null) {
            cloudVersions.putAll(versions);
        }
        notifyDataSetChanged();
    }

    public void selectPackages(List<InstalledApp> itemsToSelect) {
        if (itemsToSelect == null) {
            return;
        }
        for (InstalledApp item : itemsToSelect) {
            selected.add(item.packageName);
        }
        notifyDataSetChanged();
    }

    public InstalledApp getItemAt(int position) {
        if (position < 0 || position >= items.size()) {
            return null;
        }
        return items.get(position);
    }

    public boolean isSelected(int position) {
        InstalledApp item = getItemAt(position);
        return item != null && selected.contains(item.packageName);
    }

    public void toggle(int position) {
        InstalledApp item = getItemAt(position);
        if (item == null) {
            return;
        }
        if (!selected.remove(item.packageName)) {
            selected.add(item.packageName);
        }
        notifyDataSetChanged();
    }

    public void selectAll() {
        for (InstalledApp item : items) {
            selected.add(item.packageName);
        }
        notifyDataSetChanged();
    }

    public void clearSelection() {
        selected.clear();
        notifyDataSetChanged();
    }

    public int selectedCount() {
        return selected.size();
    }

    public List<InstalledApp> selectedItems() {
        List<InstalledApp> result = new ArrayList<>();
        for (InstalledApp item : items) {
            if (selected.contains(item.packageName)) {
                result.add(item);
            }
        }
        return result;
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Object getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.row_app, parent, false);
            holder = new ViewHolder();
            holder.check = convertView.findViewById(R.id.app_check);
            holder.icon = convertView.findViewById(R.id.app_icon);
            holder.name = convertView.findViewById(R.id.app_name);
            holder.meta = convertView.findViewById(R.id.app_meta);
            holder.cloud = convertView.findViewById(R.id.app_cloud);
            holder.cloudVersion = convertView.findViewById(R.id.app_cloud_version);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        InstalledApp item = items.get(position);
        holder.name.setText(item.label);
        holder.meta.setText(item.metaText());
        holder.check.setChecked(selected.contains(item.packageName));
        String versionText = cloudVersions.get(item.packageName);
        if (versionText == null || versionText.isEmpty()) {
            holder.cloudVersion.setVisibility(View.GONE);
        } else {
            holder.cloudVersion.setVisibility(View.VISIBLE);
            holder.cloudVersion.setText(versionText);
        }
        String cloudText = cloudTexts.get(item.packageName);
        if (cloudText == null || cloudText.isEmpty()) {
            holder.cloud.setVisibility(View.GONE);
        } else {
            holder.cloud.setVisibility(View.VISIBLE);
            holder.cloud.setText(cloudText);
            Integer color = cloudColors.get(item.packageName);
            holder.cloud.setTextColor(ThemeHelper.tone(context,
                    color == null ? ThemeHelper.TONE_MUTED : color));
            // 只有"待上传"(rank 0)用红色大字号；"需更新"(rank 1)恢复 11sp
            boolean emphasize = item.cloudRank == 0;
            holder.cloud.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, emphasize ? 15 : 13);
        }
        if (item.icon != null) {
            holder.icon.setImageDrawable(item.icon);
        } else {
            holder.icon.setImageResource(R.drawable.ic_file);
        }
        // 选中行高亮统一由 ListView 的 selector 负责
        convertView.setSelected(selected.contains(item.packageName));
        return convertView;
    }

    private static final class ViewHolder {
        CheckBox check;
        ImageView icon;
        TextView name;
        TextView meta;
        TextView cloud;
        TextView cloudVersion;
    }
}
