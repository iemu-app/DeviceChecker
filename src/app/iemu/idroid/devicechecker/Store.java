// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker;

import android.content.Context;
import android.content.SharedPreferences;

import app.iemu.idroid.devicechecker.core.Result;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * What outlives the process: every check's last result, and the records some
 * checks keep across runs (network runs, shares received, the background
 * check's starting point, the guided run and the last boot it saw end, what
 * su showed of this boot's Root switch, and whether the KernelSU manager ever
 * allowed DeviceChecker). iOS may end the app while the person is in another
 * app, and a share can arrive when no check is running; both still count.
 */
public final class Store {
    public static final String NETWORK_RUNS = "network_runs";
    public static final String SHARES = "shares";
    public static final String BACKGROUND = "background";
    public static final String GUIDE = "guide";
    public static final String BOOT = "boot";
    /** What su showed of the Root switch, and in which boot (guide.BootState). */
    public static final String ROOT = "root";
    /** When su first gave DeviceChecker root: the KernelSU manager allows it from then on. */
    public static final String SU_ALLOWED = "su_allowed";

    private final SharedPreferences mResults;
    private final SharedPreferences mState;

    public Store(Context context) {
        mResults = context.getSharedPreferences("results", Context.MODE_PRIVATE);
        mState = context.getSharedPreferences("state", Context.MODE_PRIVATE);
    }

    public synchronized Result result(String id) {
        String text = mResults.getString(id, null);
        if (text == null) return null;
        try {
            return Result.fromJson(new JSONObject(text));
        } catch (JSONException | IllegalArgumentException e) {
            return null;
        }
    }

    public synchronized void saveResult(String id, Result result) {
        try {
            mResults.edit().putString(id, result.toJson().toString()).apply();
        } catch (JSONException ignored) {
            // A result that cannot be written stays in memory only.
        }
    }

    /** The records under the name, oldest first. */
    public synchronized List<JSONObject> records(String name) {
        List<JSONObject> records = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(mState.getString(name, "[]"));
            for (int i = 0; i < array.length(); i++) records.add(array.getJSONObject(i));
        } catch (JSONException ignored) {
            // Unreadable records count as none.
        }
        return records;
    }

    /** Adds a record, keeping the newest max of them; written to disk before it returns. */
    public synchronized void addRecord(String name, JSONObject record, int max) {
        List<JSONObject> records = records(name);
        records.add(record);
        while (records.size() > max) records.remove(0);
        mState.edit().putString(name, new JSONArray(records).toString()).commit();
    }

    public synchronized JSONObject object(String name) {
        String text = mState.getString(name, null);
        try {
            return text == null ? null : new JSONObject(text);
        } catch (JSONException e) {
            return null;
        }
    }

    /** Writes the object to disk before it returns: the process may not live much longer. */
    public synchronized void putObject(String name, JSONObject value) {
        if (value == null) mState.edit().remove(name).commit();
        else mState.edit().putString(name, value.toString()).commit();
    }

    /** Forgets every result and record, except that the KernelSU manager allows DeviceChecker: the manager still does. */
    public synchronized void clear() {
        String allowed = mState.getString(SU_ALLOWED, null);
        mResults.edit().clear().apply();
        SharedPreferences.Editor state = mState.edit().clear();
        if (allowed != null) state.putString(SU_ALLOWED, allowed);
        state.apply();
    }
}
