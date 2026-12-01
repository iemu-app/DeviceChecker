// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.os.CancellationSignal;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.Session;
import app.iemu.idroid.devicechecker.Store;
import app.iemu.idroid.devicechecker.core.Answer;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Prompt;
import app.iemu.idroid.devicechecker.core.PromptHandle;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Fmt;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Sharing from iOS into Android: the iOS share sheet's "Android" entry lists
 * Android's share targets, DeviceChecker among them. ShareReceiverActivity
 * records each share (sizes and SHA-256); a share that arrives while this
 * check is not running still counts.
 */
public final class ShareInCheck extends Check {
    public static final String ID = "share_in";

    public ShareInCheck() {
        super(ID, Section.IOS, R.string.check_share_in, R.string.check_share_in_desc, Kind.INTERACTIVE);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Store store = Session.get(context).store();
        long start = System.currentTimeMillis();
        PromptHandle prompt = reporter.show(Prompt.action(context.getString(R.string.share_in_prompt,
                context.getString(R.string.app_name)), R.string.answer_done).build());
        Answer answer;
        List<JSONObject> received;
        while (true) {
            answer = prompt.await(1000);
            received = since(store.records(Store.SHARES), start);
            boolean file = false;
            boolean text = false;
            for (JSONObject receipt : received) {
                JSONArray files = receipt.optJSONArray("files");
                if (files != null && files.length() > 0) file = true;
                if (receipt.has("text")) text = true;
            }
            prompt.setLive(context.getString(R.string.share_in_live, context.getString(file ? R.string.value_yes : R.string.value_no),
                    context.getString(text ? R.string.value_yes : R.string.value_no)));
            if (answer != null) break;
            if (file && text) {
                prompt.complete(Answer.EVENT);
                break;
            }
        }
        if (received.isEmpty()) {
            return answer == Answer.SKIP ? Result.builder().skip("Skipped by the person")
                    : Result.builder().fail("No share arrived from iOS");
        }
        return fromReceipts(received);
    }

    private static List<JSONObject> since(List<JSONObject> receipts, long start) {
        List<JSONObject> recent = new ArrayList<>();
        for (JSONObject receipt : receipts) if (receipt.optLong("at") >= start) recent.add(receipt);
        return recent;
    }

    /** The verdict from the shares received: PASS once anything readable arrived. */
    public static Result fromReceipts(List<JSONObject> receipts) {
        Result.Builder b = Result.builder();
        int files = 0;
        int texts = 0;
        int errors = 0;
        long bytes = 0;
        for (JSONObject receipt : receipts) {
            b.line("share %s (%s) at %d:", receipt.optString("action"), receipt.optString("type"), receipt.optLong("at"));
            JSONArray list = receipt.optJSONArray("files");
            for (int i = 0; list != null && i < list.length(); i++) {
                JSONObject file = list.optJSONObject(i);
                if (file == null) continue;
                if (file.has("error")) {
                    errors++;
                    b.line("  file %s: %s", file.optString("name"), file.optString("error"));
                } else {
                    files++;
                    bytes += file.optLong("size");
                    b.line("  file %s, %s, %s, SHA-256 %s", file.optString("name"), file.optString("mime"),
                            Fmt.bytes(file.optLong("size")), file.optString("sha256"));
                }
            }
            JSONObject text = receipt.optJSONObject("text");
            if (text != null) {
                texts++;
                b.line("  text: %d characters, SHA-256 %s", text.optInt("length"), text.optString("sha256"));
            }
        }
        b.metric("shares", receipts.size()).metric("files", files).metric("texts", texts).metric("unreadable_files", errors)
                .metric("bytes", bytes);
        b.key(files + " files · " + texts + " texts");
        String summary = "Received " + files + " file(s) (" + Fmt.bytes(bytes) + ") and " + texts + " text(s) from iOS";
        if (files == 0 && texts == 0) return b.fail(errors > 0 ? "A share arrived but its files could not be read" : "A share arrived empty");
        if (errors > 0) return b.warn(summary + "; " + errors + " file(s) could not be read");
        return b.pass(summary);
    }
}
