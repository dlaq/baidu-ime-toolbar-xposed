package app.moli.strokelookup;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Persists recent lookup history and favorite tricky characters in SharedPreferences.
 */
public final class HistoryStore {
    private static final String PREF_NAME = "stroke_lookup_prefs";
    private static final String KEY_HISTORY = "recent_cps";
    private static final String KEY_FAVORITES = "favorite_cps";
    private static final int MAX_HISTORY = 40;
    private static final int MAX_FAVORITES = 200;

    private final SharedPreferences prefs;

    public HistoryStore(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public List<Integer> getHistory() {
        return parseList(prefs.getString(KEY_HISTORY, ""));
    }

    public List<Integer> getFavorites() {
        return parseList(prefs.getString(KEY_FAVORITES, ""));
    }

    public boolean isFavorite(int cp) {
        return getFavorites().contains(cp);
    }

    public void addHistory(int cp) {
        List<Integer> list = getHistory();
        list.remove(Integer.valueOf(cp));
        list.add(0, cp);
        while (list.size() > MAX_HISTORY) {
            list.remove(list.size() - 1);
        }
        prefs.edit().putString(KEY_HISTORY, joinList(list)).apply();
    }

    public void clearHistory() {
        prefs.edit().remove(KEY_HISTORY).apply();
    }

    public boolean toggleFavorite(int cp) {
        List<Integer> list = getFavorites();
        boolean added;
        if (list.remove(Integer.valueOf(cp))) {
            added = false;
        } else {
            list.add(0, cp);
            while (list.size() > MAX_FAVORITES) {
                list.remove(list.size() - 1);
            }
            added = true;
        }
        prefs.edit().putString(KEY_FAVORITES, joinList(list)).apply();
        return added;
    }

    public void removeFavorite(int cp) {
        List<Integer> list = getFavorites();
        if (list.remove(Integer.valueOf(cp))) {
            prefs.edit().putString(KEY_FAVORITES, joinList(list)).apply();
        }
    }

    private static List<Integer> parseList(String raw) {
        List<Integer> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        String[] parts = raw.split(",");
        for (String p : parts) {
            if (!p.isEmpty()) {
                try {
                    out.add(Integer.parseInt(p));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return out;
    }

    private static String joinList(List<Integer> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(list.get(i));
        }
        return sb.toString();
    }
}
