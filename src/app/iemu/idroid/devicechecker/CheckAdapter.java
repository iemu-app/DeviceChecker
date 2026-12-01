// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;

import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.core.Status;

import java.util.ArrayList;
import java.util.List;

/** The check list: a heading for each section, then a row per check with its status. */
final class CheckAdapter extends BaseAdapter {
    private static final int HEADING = 0;
    private static final int CHECK = 1;

    private final Context mContext;
    private final LayoutInflater mInflater;
    /** Section or Session.Entry, in list order. */
    private final List<Object> mItems = new ArrayList<>();

    CheckAdapter(Context context, List<Session.Entry> entries) {
        mContext = context;
        mInflater = LayoutInflater.from(context);
        Section section = null;
        for (Session.Entry entry : entries) {
            if (entry.check.section() != section) {
                section = entry.check.section();
                mItems.add(section);
            }
            mItems.add(entry);
        }
    }

    Session.Entry entryAt(int position) {
        Object item = mItems.get(position);
        return item instanceof Session.Entry ? (Session.Entry) item : null;
    }

    @Override
    public int getCount() {
        return mItems.size();
    }

    @Override
    public Object getItem(int position) {
        return mItems.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public int getViewTypeCount() {
        return 2;
    }

    @Override
    public int getItemViewType(int position) {
        return mItems.get(position) instanceof Section ? HEADING : CHECK;
    }

    @Override
    public boolean isEnabled(int position) {
        return getItemViewType(position) == CHECK;
    }

    @Override
    public boolean areAllItemsEnabled() {
        return false;
    }

    @Override
    public View getView(int position, View view, ViewGroup parent) {
        Object item = mItems.get(position);
        if (item instanceof Section) {
            TextView heading = (TextView) (view != null ? view : mInflater.inflate(R.layout.item_section, parent, false));
            heading.setText(((Section) item).title);
            return heading;
        }
        if (view == null) view = mInflater.inflate(R.layout.item_check, parent, false);
        Session.Entry entry = (Session.Entry) item;
        ((TextView) view.findViewById(R.id.check_title)).setText(entry.check.title());
        ((TextView) view.findViewById(R.id.check_description)).setText(entry.check.description());
        TextView status = view.findViewById(R.id.check_status);
        status.setText(MainActivity.statusLabel(entry.status));
        status.setTextColor(mContext.getColor(color(entry.status)));
        TextView summary = view.findViewById(R.id.check_summary);
        CharSequence line = summaryLine(entry);
        summary.setText(line);
        summary.setVisibility(line == null ? View.GONE : View.VISIBLE);
        return view;
    }

    /** While it runs, the check's progress; afterwards its key metric and summary. */
    private static CharSequence summaryLine(Session.Entry entry) {
        if (entry.status == Status.RUNNING || entry.status == Status.WAITING) return entry.progress;
        Result result = entry.result;
        if (result == null) return null;
        if (result.key == null || result.key.isEmpty()) return result.summary;
        return result.key + " · " + result.summary;
    }

    static int color(Status status) {
        switch (status) {
            case PASS: return R.color.status_pass;
            case WARN: return R.color.status_warn;
            case FAIL: return R.color.status_fail;
            case INFO: return R.color.status_info;
            case RUNNING:
            case WAITING: return R.color.status_running;
            default: return R.color.status_neutral;
        }
    }
}
