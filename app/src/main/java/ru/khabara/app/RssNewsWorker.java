package ru.khabara.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.text.Html;
import android.text.TextUtils;

import androidx.core.app.NotificationCompat;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class RssNewsWorker extends Worker {
    private static final String FEED_URL = "https://khabara.ru/rss.xml";
    private static final String PREFS = "rss_news_state";
    private static final String LAST_ITEM = "last_item_key";
    private static final String CHANNEL_ID = "khabara_news";

    public RssNewsWorker(Context context, WorkerParameters params) {
        super(context, params);
    }

    private static class NewsItem {
        String title = "Новая новость на Khabara.Ru";
        String link = "https://khabara.ru/";
        String description = "";
        String key = "";
    }

    @Override
    public Result doWork() {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(FEED_URL).openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setRequestProperty("User-Agent", "KhabarovskAndroid/0.1");
            connection.setRequestProperty("Accept", "application/rss+xml, application/xml, text/xml");
            connection.connect();
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return Result.retry();

            List<NewsItem> items;
            try (InputStream input = connection.getInputStream()) {
                items = parseFeed(input);
            }
            if (items.isEmpty()) return Result.success();

            SharedPreferences prefs = getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String previousKey = prefs.getString(LAST_ITEM, null);
            String newestKey = items.get(0).key;

            // Первое выполнение только запоминает последнюю публикацию, не отправляя старые новости.
            if (previousKey == null) {
                prefs.edit().putString(LAST_ITEM, newestKey).apply();
                return Result.success();
            }
            if (previousKey.equals(newestKey)) return Result.success();

            List<NewsItem> unseen = new ArrayList<>();
            for (NewsItem item : items) {
                if (item.key.equals(previousKey)) break;
                unseen.add(item);
            }
            Collections.reverse(unseen);
            // Не более пяти уведомлений за один проход, чтобы не перегружать пользователя.
            int start = Math.max(0, unseen.size() - 5);
            for (int i = start; i < unseen.size(); i++) {
                sendNotification(unseen.get(i));
            }
            prefs.edit().putString(LAST_ITEM, newestKey).apply();
            return Result.success();
        } catch (Exception e) {
            return Result.retry();
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private List<NewsItem> parseFeed(InputStream input) throws Exception {
        List<NewsItem> items = new ArrayList<>();
        XmlPullParser parser = XmlPullParserFactory.newInstance().newPullParser();
        parser.setInput(input, StandardCharsets.UTF_8.name());
        NewsItem current = null;
        String tag = null;
        int event;
        while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                tag = parser.getName();
                if ("item".equalsIgnoreCase(tag) || "entry".equalsIgnoreCase(tag)) current = new NewsItem();
                else if (current != null && "link".equalsIgnoreCase(tag)) {
                    String href = parser.getAttributeValue(null, "href");
                    if (!TextUtils.isEmpty(href)) current.link = href;
                }
            } else if (event == XmlPullParser.TEXT && current != null && tag != null) {
                String value = parser.getText();
                if ("title".equalsIgnoreCase(tag)) current.title = value.trim();
                else if ("link".equalsIgnoreCase(tag) && !TextUtils.isEmpty(value.trim())) current.link = value.trim();
                else if ("description".equalsIgnoreCase(tag) || "summary".equalsIgnoreCase(tag) || "content:encoded".equalsIgnoreCase(tag)) current.description = value.trim();
                else if ("guid".equalsIgnoreCase(tag) || "id".equalsIgnoreCase(tag)) current.key = value.trim();
            } else if (event == XmlPullParser.END_TAG) {
                String end = parser.getName();
                if (current != null && ("item".equalsIgnoreCase(end) || "entry".equalsIgnoreCase(end))) {
                    if (TextUtils.isEmpty(current.key)) current.key = current.link;
                    if (TextUtils.isEmpty(current.key)) current.key = current.title;
                    items.add(current);
                    current = null;
                }
                tag = null;
            }
        }
        return items;
    }

    private void sendNotification(NewsItem item) {
        Context context = getApplicationContext();
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Новости Khabara.Ru", NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("Уведомления о новых публикациях на Khabara.Ru");
            manager.createNotificationChannel(channel);
        }

        Intent open = new Intent(context, MainActivity.class);
        open.putExtra(MainActivity.EXTRA_OPEN_URL, item.link);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int id = item.key.hashCode();
        PendingIntent pending = PendingIntent.getActivity(context, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));

        String description = item.description == null ? "" : Html.fromHtml(item.description, Html.FROM_HTML_MODE_COMPACT).toString().trim();
        if (description.length() > 180) description = description.substring(0, 177) + "…";
        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(item.title)
                .setContentText(TextUtils.isEmpty(description) ? "Новая публикация на Khabara.Ru" : description)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(TextUtils.isEmpty(description) ? "Новая публикация на Khabara.Ru" : description))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);
        manager.notify(id, builder.build());
    }
}
