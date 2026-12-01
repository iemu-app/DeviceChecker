// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCrypto;
import android.media.MediaDrm;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.CancellationSignal;
import android.util.Base64;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Assets;
import app.iemu.idroid.devicechecker.util.Fmt;
import app.iemu.idroid.devicechecker.util.Media;
import app.iemu.idroid.devicechecker.util.Yuv;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * ClearKey playback: MediaDrm gives MediaCrypto the key of ck.mp4 (60 CENC
 * encrypted H.264 samples), and the hardware decoder must turn them into the
 * right picture. With a wrong key the same file must not decode correctly.
 */
public final class ClearKeyCheck extends Check {
    private static final UUID CLEARKEY = new UUID(0xe2719d58a985b3c9L, 0x781ab030af78d30eL);
    private static final byte[] KEY_ID = Fmt.unhex("0102030405060708090a0b0c0d0e0f10");
    private static final byte[] KEY = Fmt.unhex("a0a1a2a3a4a5a6a7a8a9aaabacadaeaf");
    private static final byte[] WRONG_KEY = new byte[16];
    private static final int SAMPLES = 60;
    private static final int[] CENTER = {81, 90, 240};

    public ClearKeyCheck() {
        super("clearkey", Section.GRAPHICS, R.string.check_clearkey, R.string.check_clearkey_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        reporter.progress(context.getString(R.string.clearkey_progress));
        Result.Builder b = Result.builder();
        boolean supported = MediaDrm.isCryptoSchemeSupported(CLEARKEY);
        b.metric("clearkey_supported", supported);
        List<String> schemes = new ArrayList<>();
        for (UUID scheme : MediaDrm.getSupportedCryptoSchemes()) schemes.add(scheme.toString());
        b.metric("crypto_schemes", String.join(", ", schemes));
        if (!supported) return b.fail("ClearKey is not supported");

        Media.Decoded right = play(context, KEY, "right key", b, signal);
        b.metric("encrypted_samples", right.encryptedSamples).metric("frames", right.frames)
                .metric("first_frame_center", Yuv.text(right.firstCenter)).metric("expected_center", Yuv.text(CENTER))
                .metric("decode_fps", right.fps());
        boolean rightOk = right.encryptedSamples == SAMPLES && right.frames == SAMPLES && Yuv.near(right.firstCenter, CENTER, 8);

        // A wrong key must fail somewhere: the codec refuses, or the picture comes out wrong.
        String wrongOutcome;
        try {
            Media.Decoded wrong = play(context, WRONG_KEY, "wrong key", b, signal);
            boolean looksRight = wrong.frames == SAMPLES && Yuv.near(wrong.firstCenter, CENTER, 8);
            wrongOutcome = looksRight ? "decoded the correct picture (it should not)"
                    : "decoded " + wrong.frames + " frames with " + Yuv.text(wrong.firstCenter) + " (wrong, as expected)";
        } catch (MediaCodec.CryptoException | IllegalStateException e) {
            wrongOutcome = "refused (" + e.getClass().getSimpleName() + ")";
        }
        b.metric("wrong_key", wrongOutcome);
        boolean wrongOk = !wrongOutcome.startsWith("decoded the correct");
        b.key(right.frames + "/" + SAMPLES + " frames");
        String summary = "Right key: " + right.encryptedSamples + " encrypted samples, " + right.frames + " frames, center "
                + Yuv.text(right.firstCenter) + "; wrong key " + wrongOutcome;
        return rightOk && wrongOk ? b.pass(summary) : b.fail(summary);
    }

    private static Media.Decoded play(Context context, byte[] key, String label, Result.Builder b,
                                      CancellationSignal signal) throws Exception {
        MediaDrm drm = new MediaDrm(CLEARKEY);
        MediaCrypto crypto = null;
        MediaExtractor extractor = null;
        MediaCodec codec = null;
        try {
            if (key == KEY) {
                b.metric("drm_vendor", drm.getPropertyString(MediaDrm.PROPERTY_VENDOR))
                        .metric("drm_version", drm.getPropertyString(MediaDrm.PROPERTY_VERSION));
            }
            byte[] session = drm.openSession();
            // WebM initialization data is the key ID itself.
            MediaDrm.KeyRequest request = drm.getKeyRequest(session, KEY_ID, "webm", MediaDrm.KEY_TYPE_STREAMING, null);
            b.line(label + " key request: " + new String(request.getData(), StandardCharsets.UTF_8));
            String response = "{\"keys\":[{\"kty\":\"oct\",\"kid\":\"" + base64(KEY_ID) + "\",\"k\":\"" + base64(key) + "\"}]}";
            drm.provideKeyResponse(session, response.getBytes(StandardCharsets.UTF_8));
            crypto = new MediaCrypto(CLEARKEY, session);
            extractor = Assets.extractor(context, "ck.mp4");
            int track = Media.selectTrack(extractor, "video/");
            if (track < 0) throw new IllegalStateException("ck.mp4 has no video track");
            MediaFormat format = extractor.getTrackFormat(track);
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            if (key == KEY) b.metric("decoder", codec.getName());
            return Media.decode(extractor, format, codec, crypto, signal, 30_000);
        } finally {
            if (codec != null) codec.release();
            if (extractor != null) extractor.release();
            if (crypto != null) crypto.release();
            drm.close();
        }
    }

    private static String base64(byte[] bytes) {
        return Base64.encodeToString(bytes, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }
}
