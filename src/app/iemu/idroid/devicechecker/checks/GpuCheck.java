// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.checks;

import android.content.Context;
import android.opengl.EGL14;
import android.opengl.GLES30;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.SystemClock;

import app.iemu.idroid.devicechecker.R;
import app.iemu.idroid.devicechecker.core.Check;
import app.iemu.idroid.devicechecker.core.Kind;
import app.iemu.idroid.devicechecker.core.Reporter;
import app.iemu.idroid.devicechecker.core.Result;
import app.iemu.idroid.devicechecker.core.Section;
import app.iemu.idroid.devicechecker.util.Egl;
import app.iemu.idroid.devicechecker.util.Fmt;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * OpenGL ES 3 offscreen: the driver's strings, a known pattern drawn and read
 * back pixel by pixel (the guest's Mesa forwarding to the host's Metal must
 * give exactly these colours), then a fill-rate benchmark at 1920x1080 with a
 * moderately heavy fragment shader.
 */
public final class GpuCheck extends Check {
    private static final int PATTERN = 256;
    private static final int BENCH_WIDTH = 1920;
    private static final int BENCH_HEIGHT = 1080;
    private static final long BENCH_MS = 3000;

    /** A full-screen triangle from gl_VertexID alone, so no vertex buffer is needed. */
    private static final String VERTEX = "#version 300 es\n"
            + "void main() {\n"
            + "  vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));\n"
            + "  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);\n"
            + "}\n";
    /** Red, green, blue and yellow quadrants (bottom left, bottom right, top left, top right). */
    private static final String QUADRANTS = "#version 300 es\n"
            + "precision mediump float;\n"
            + "uniform vec2 uSize;\n"
            + "out vec4 color;\n"
            + "void main() {\n"
            + "  vec2 uv = gl_FragCoord.xy / uSize;\n"
            + "  if (uv.x < 0.5) color = uv.y < 0.5 ? vec4(1.0, 0.0, 0.0, 1.0) : vec4(0.0, 0.0, 1.0, 1.0);\n"
            + "  else color = uv.y < 0.5 ? vec4(0.0, 1.0, 0.0, 1.0) : vec4(1.0, 1.0, 0.0, 1.0);\n"
            + "}\n";
    /** About a hundred ALU operations per pixel, trigonometry included. */
    private static final String HEAVY = "#version 300 es\n"
            + "precision highp float;\n"
            + "uniform vec2 uSize;\n"
            + "uniform float uTime;\n"
            + "out vec4 color;\n"
            + "void main() {\n"
            + "  vec2 p = gl_FragCoord.xy / uSize - 0.5;\n"
            + "  vec3 c = vec3(0.0);\n"
            + "  for (int i = 0; i < 24; i++) {\n"
            + "    float f = float(i) * 0.13 + uTime;\n"
            + "    p = vec2(p.x * cos(f) - p.y * sin(f), p.x * sin(f) + p.y * cos(f)) * 1.02 + 0.01;\n"
            + "    c += vec3(fract(p.x * 3.0), fract(p.y * 5.0), fract((p.x + p.y) * 7.0)) * 0.04;\n"
            + "  }\n"
            + "  color = vec4(c, 1.0);\n"
            + "}\n";

    public GpuCheck() {
        super("gpu", Section.GRAPHICS, R.string.check_gpu, R.string.check_gpu_desc, Kind.AUTOMATIC);
    }

    @Override
    public Result run(Context context, Reporter reporter, CancellationSignal signal) throws Exception {
        Result.Builder b = Result.builder();
        reporter.progress(context.getString(R.string.gpu_progress_pattern));
        Egl egl = new Egl(false, false);
        List<Integer> objects = new ArrayList<>();
        try {
            egl.pbuffer(16, 16);
            b.metric("egl_vendor", egl.query(EGL14.EGL_VENDOR)).metric("egl_version", egl.query(EGL14.EGL_VERSION))
                    .metric("egl_client_apis", egl.query(EGL14.EGL_CLIENT_APIS));
            String renderer = GLES30.glGetString(GLES30.GL_RENDERER);
            b.metric("gl_vendor", GLES30.glGetString(GLES30.GL_VENDOR)).metric("gl_renderer", renderer)
                    .metric("gl_version", GLES30.glGetString(GLES30.GL_VERSION))
                    .metric("glsl_version", GLES30.glGetString(GLES30.GL_SHADING_LANGUAGE_VERSION));
            String extensions = GLES30.glGetString(GLES30.GL_EXTENSIONS);
            b.metric("gl_extensions", extensions == null ? 0 : extensions.trim().split("\\s+").length);
            int[] value = new int[1];
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, value, 0);
            b.metric("max_texture_size", value[0]);
            b.line("GL_EXTENSIONS: " + extensions);

            int[] vao = new int[1];
            GLES30.glGenVertexArrays(1, vao, 0);
            GLES30.glBindVertexArray(vao[0]);

            // The pattern, then a magenta square cleared with the scissor in the middle.
            framebuffer(PATTERN, PATTERN, objects);
            int quadrants = program(VERTEX, QUADRANTS);
            GLES30.glUseProgram(quadrants);
            GLES30.glUniform2f(GLES30.glGetUniformLocation(quadrants, "uSize"), PATTERN, PATTERN);
            GLES30.glViewport(0, 0, PATTERN, PATTERN);
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST);
            GLES30.glScissor(PATTERN / 2 - 8, PATTERN / 2 - 8, 16, 16);
            GLES30.glClearColor(1f, 0f, 1f, 1f);
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST);
            int[][] probes = {
                {PATTERN / 4, PATTERN / 4, 255, 0, 0}, {3 * PATTERN / 4, PATTERN / 4, 0, 255, 0},
                {PATTERN / 4, 3 * PATTERN / 4, 0, 0, 255}, {3 * PATTERN / 4, 3 * PATTERN / 4, 255, 255, 0},
                {PATTERN / 2, PATTERN / 2, 255, 0, 255},
            };
            StringBuilder mismatches = new StringBuilder();
            for (int[] probe : probes) {
                int[] rgba = pixel(probe[0], probe[1]);
                boolean match = Math.abs(rgba[0] - probe[2]) <= 2 && Math.abs(rgba[1] - probe[3]) <= 2
                        && Math.abs(rgba[2] - probe[4]) <= 2 && rgba[3] >= 253;
                b.line("pixel (%d,%d): got %d,%d,%d,%d, want %d,%d,%d,255%s", probe[0], probe[1], rgba[0], rgba[1],
                        rgba[2], rgba[3], probe[2], probe[3], probe[4], match ? "" : "  MISMATCH");
                if (!match) mismatches.append(" (").append(probe[0]).append(',').append(probe[1]).append(')');
            }
            int error = GLES30.glGetError();
            if (error != GLES30.GL_NO_ERROR) b.line("glGetError after the pattern: 0x" + Integer.toHexString(error));
            b.metric("pattern", mismatches.length() == 0 ? "match" : "mismatch at" + mismatches);

            // Fill rate: each frame one full-screen pass of the heavy shader, timed with glFinish.
            reporter.progress(context.getString(R.string.gpu_progress_bench));
            framebuffer(BENCH_WIDTH, BENCH_HEIGHT, objects);
            long compileStart = SystemClock.elapsedRealtimeNanos();
            int heavy = program(VERTEX, HEAVY);
            GLES30.glUseProgram(heavy);
            GLES30.glUniform2f(GLES30.glGetUniformLocation(heavy, "uSize"), BENCH_WIDTH, BENCH_HEIGHT);
            int time = GLES30.glGetUniformLocation(heavy, "uTime");
            GLES30.glViewport(0, 0, BENCH_WIDTH, BENCH_HEIGHT);
            GLES30.glUniform1f(time, 0f);
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);
            GLES30.glFinish();
            b.metric("first_frame_ms", (SystemClock.elapsedRealtimeNanos() - compileStart) / 1e6);
            for (int i = 0; i < 3; i++) frame(time, i);
            int frames = 0;
            long begin = SystemClock.elapsedRealtimeNanos();
            long end = begin + BENCH_MS * 1_000_000L;
            long now;
            do {
                if (signal.isCanceled()) throw new OperationCanceledException();
                frame(time, frames++);
                now = SystemClock.elapsedRealtimeNanos();
            } while (now < end);
            double fps = frames / ((now - begin) / 1e9);
            b.metric("fill_fps_1080p", fps).metric("fill_mpixels_s", fps * BENCH_WIDTH * BENCH_HEIGHT / 1e6);
            error = GLES30.glGetError();
            if (error != GLES30.GL_NO_ERROR) b.line("glGetError after the benchmark: 0x" + Integer.toHexString(error));

            b.key(Fmt.f1(fps) + " fps @1080p");
            String summary = renderer + "; " + Fmt.f1(fps) + " frames/s of the 1080p shader";
            if (mismatches.length() > 0) return b.fail("The drawn pattern read back wrong at" + mismatches + "; " + summary);
            return b.pass("Pattern read back exactly; " + summary);
        } finally {
            int[] ids = new int[1];
            for (int i = 0; i < objects.size(); i += 2) {
                ids[0] = objects.get(i);
                GLES30.glDeleteFramebuffers(1, ids, 0);
                ids[0] = objects.get(i + 1);
                GLES30.glDeleteRenderbuffers(1, ids, 0);
            }
            egl.close();
        }
    }

    private static void frame(int time, int index) {
        GLES30.glUniform1f(time, index * 0.016f);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);
        GLES30.glFinish();
    }

    /** Binds a new RGBA8 framebuffer; records its framebuffer and renderbuffer to delete. */
    private static void framebuffer(int width, int height, List<Integer> objects) {
        int[] ids = new int[2];
        GLES30.glGenFramebuffers(1, ids, 0);
        GLES30.glGenRenderbuffers(1, ids, 1);
        objects.add(ids[0]);
        objects.add(ids[1]);
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, ids[1]);
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_RGBA8, width, height);
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0]);
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_RENDERBUFFER, ids[1]);
        int status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER);
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException(width + "x" + height + " framebuffer incomplete: 0x" + Integer.toHexString(status));
        }
    }

    private static int[] pixel(int x, int y) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        GLES30.glReadPixels(x, y, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer);
        return new int[] {buffer.get(0) & 0xff, buffer.get(1) & 0xff, buffer.get(2) & 0xff, buffer.get(3) & 0xff};
    }

    private static int program(String vertex, String fragment) {
        int program = GLES30.glCreateProgram();
        GLES30.glAttachShader(program, shader(GLES30.GL_VERTEX_SHADER, vertex));
        GLES30.glAttachShader(program, shader(GLES30.GL_FRAGMENT_SHADER, fragment));
        GLES30.glLinkProgram(program);
        int[] linked = new int[1];
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0);
        if (linked[0] == 0) throw new IllegalStateException("link failed: " + GLES30.glGetProgramInfoLog(program));
        return program;
    }

    private static int shader(int type, String source) {
        int shader = GLES30.glCreateShader(type);
        GLES30.glShaderSource(shader, source);
        GLES30.glCompileShader(shader);
        int[] compiled = new int[1];
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) throw new IllegalStateException("shader compile failed: " + GLES30.glGetShaderInfoLog(shader));
        return shader;
    }
}
