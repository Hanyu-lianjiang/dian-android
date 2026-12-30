package fr.kdns.weiyun.dormmonitor;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public class DormWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "fr.kdns.weiyun.dormmonitor.ACTION_REFRESH";
    public static final String PREFS_NAME = "dorm_widget_preferences";
    public static final String PREF_SELECTOR_PREFIX = "selector_";
    static final String PREF_BOUND_ID_PREFIX = "selector_is_id_";

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA).withZone(SHANGHAI);

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        // One response covers every instance. Never erase a good reading on a
        // launcher redraw or when the OS asks us to update several instances.
        WidgetSync.request(context);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_dorm_electric);
        WidgetAppearance.fitLabels(views, context.getResources().getConfiguration().fontScale, options);
        manager.partiallyUpdateAppWidget(id, views);
    }

    @Override
    public void onDeleted(Context context, int[] appWidgetIds) {
        for (int appWidgetId : appWidgetIds) {
            WidgetAppearance.forgetStatus(context, appWidgetId);
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(PREF_SELECTOR_PREFIX + appWidgetId)
                    .remove(PREF_BOUND_ID_PREFIX + appWidgetId)
                    .apply();
        }
        super.onDeleted(context, appWidgetIds);
    }

    @Override
    public void onDisabled(Context context) {
        WidgetSync.stop(context);
        super.onDisabled(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!ACTION_REFRESH.equals(intent.getAction())) {
            super.onReceive(context, intent);
            return;
        }

        WidgetSync.fromBroadcast(context.getApplicationContext(), goAsync());
    }

    static void showStatus(Context context, int id, String text, String style) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_dorm_electric);
        views.setTextViewText(R.id.widget_status, text);
        WidgetAppearance.updateBadge(context, views, id, style);
        AppWidgetManager.getInstance(context).partiallyUpdateAppWidget(id, views);
    }

    static int[] getWidgetIds(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        ComponentName component = new ComponentName(context, DormWidgetProvider.class);
        return manager.getAppWidgetIds(component);
    }

    static String widgetSelector(Context context, int appWidgetId) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(PREF_SELECTOR_PREFIX + appWidgetId, "")
                .trim();
    }

    static void renderDorm(Context context, int id, JSONObject dorm) {
        renderData(context, id, DormData.from(dorm));
    }

    private static void renderData(Context context, int appWidgetId, DormData data) {
        RemoteViews views = baseViews(context);
        boolean low = "ok".equals(data.status) && data.remaining != null && data.remaining < data.lowThreshold;
        String style = low ? WidgetAppearance.WARNING : statusStyle(data.status);
        views.setTextViewText(R.id.widget_location, data.location);
        views.setTextViewText(R.id.widget_remaining, data.remaining == null ? "--" : String.format(Locale.US, "%.2f", data.remaining));
        views.setTextViewText(R.id.widget_status, low ? "电量偏低" : statusText(data.status));
        WidgetAppearance.apply(context, views, appWidgetId, style);
        views.setTextViewText(R.id.widget_updated, "数据 " + formatTime(data.fetchedAt)
                + " · 同步 " + TIME_FORMAT.format(Instant.now()));
        setWidgetClick(views, context, appWidgetId, data.id);
        AppWidgetManager.getInstance(context).updateAppWidget(appWidgetId, views);
    }

    static void renderUnavailable(Context context, int appWidgetId, boolean loginRequired) {
        RemoteViews views = baseViews(context);
        views.setTextViewText(R.id.widget_location, loginRequired ? "请打开应用重新登录" : "请在设置中更换宿舍");
        views.setTextViewText(R.id.widget_remaining, "--");
        views.setTextViewText(R.id.widget_status, loginRequired ? "未登录" : "宿舍不可用");
        WidgetAppearance.apply(context, views, appWidgetId, WidgetAppearance.ERROR);
        views.setTextViewText(R.id.widget_updated, loginRequired ? "登录后恢复同步" : "未找到已选宿舍");
        setWidgetClick(views, context, appWidgetId, null);
        AppWidgetManager.getInstance(context).updateAppWidget(appWidgetId, views);
    }

    private static RemoteViews baseViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_dorm_electric);
        views.setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(context, 41000,
                new Intent(context, DormWidgetProvider.class).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        return views;
    }

    private static void setWidgetClick(RemoteViews views, Context context, int appWidgetId, String dormId) {
        Intent intent = new Intent(context, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (dormId != null) intent.putExtra("dorm_id", dormId);
        PendingIntent pendingIntent = PendingIntent.getActivity(context, 30_000 + appWidgetId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_root, pendingIntent);
    }

    private static String statusStyle(String status) {
        if ("ok".equals(status)) {
            return WidgetAppearance.NORMAL;
        }
        if ("needs_rebind".equals(status)) {
            return WidgetAppearance.ERROR;
        }
        return WidgetAppearance.WARNING;
    }

    private static String statusText(String status) {
        if ("ok".equals(status)) {
            return "正常";
        }
        if ("needs_rebind".equals(status)) {
            return "需重新绑定";
        }
        if ("stale".equals(status)) {
            return "数据过期";
        }
        if ("starting".equals(status)) return "上游查询中";
        if ("not_configured".equals(status)) return "未配置";
        return "状态未知";
    }

    private static String formatTime(String value) {
        if (value == null || value.isEmpty()) {
            return "--";
        }
        try {
            return TIME_FORMAT.format(Instant.parse(value));
        } catch (Exception ignored) {
            return "--";
        }
    }

    private static final class DormData {
        private final String id;
        private final String location;
        private final String status;
        private final Double remaining;
        private final String fetchedAt;
        private final double lowThreshold;

        private DormData(String id, String location, String status, Double remaining, String fetchedAt, double lowThreshold) {
            this.id = id;
            this.location = location;
            this.status = status;
            this.remaining = remaining;
            this.fetchedAt = fetchedAt;
            this.lowThreshold = lowThreshold;
        }

        private static DormData from(JSONObject dorm) {
            JSONObject location = dorm.optJSONObject("location");
            String building = location == null ? "" : location.optString("building", "");
            String room = location == null ? "" : location.optString("room", "");
            String locationText = joinLocation(building, room);
            if (locationText.isEmpty()) {
                locationText = dorm.optString("roomLabel", dorm.optString("title", "宿舍信息"));
            }
            String id = dorm.optString("id", "primary");
            String status = dorm.optString("status", "stale");
            Double remaining = numberValue(dorm.opt("remaining"));
            String fetchedAt = dorm.optString("fetchedAt", "");
            return new DormData(id, locationText, status, remaining, fetchedAt, dorm.optDouble("lowThreshold", 30));
        }

        private static String joinLocation(String building, String room) {
            if (building.isEmpty()) {
                return room;
            }
            if (room.isEmpty()) {
                return building;
            }
            return building + " · " + room;
        }

        private static Double numberValue(Object value) {
            if (value == null || value == JSONObject.NULL) {
                return null;
            }
            try {
                double number = value instanceof Number ? ((Number) value).doubleValue() : Double.parseDouble(String.valueOf(value));
                return Double.isFinite(number) ? number : null;
            } catch (Exception ignored) {
                return null;
            }
        }
    }
}
