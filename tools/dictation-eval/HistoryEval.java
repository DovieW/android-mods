package com.doview.dictation.eval;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/** Runs only when explicitly instrumented. Its command output contains aggregate measurements only. */
public final class HistoryEval extends Instrumentation {
    private static final int FRAME = 1_600;
    private static final int MAX_PAIRED_CLIPS = 10;
    private int workers;
    private int replaySpeed;
    private String replaySpeedOverride;
    private int limit;
    private boolean observeLateCompletions = false;
    private boolean compareGroq;
    private boolean compareGpt;
    private int historyRows;
    private String detailReport;
    private ClassLoader app;
    private String stage = "initialization";

    @Override public void onCreate(Bundle args) {
        workers = Math.max(1, Math.min(8, Integer.parseInt(args.getString("workers", "2"))));
        replaySpeedOverride = args.getString("replay_speed");
        replaySpeed = replaySpeedOverride == null ? 1 : Math.max(1, Math.min(2, Integer.parseInt(replaySpeedOverride)));
        limit = Math.max(1, Math.min(MAX_PAIRED_CLIPS, Integer.parseInt(
            args.getString("limit", Integer.toString(MAX_PAIRED_CLIPS)))));
        observeLateCompletions = Boolean.parseBoolean(args.getString("observe_late", "false"));
        compareGroq = "groq".equals(args.getString("candidate", "live"));
        compareGpt = "gpt-transcribe".equals(args.getString("candidate", "live"));
        historyRows = Math.max(0, Integer.parseInt(args.getString("history_rows", "0")));
        detailReport = args.getString("detail_report");
        new Thread(this::evaluate, "dictation-history-eval").start();
    }

    private void evaluate() {
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        try {
            app = getTargetContext().getClassLoader();
            Field active = app.loadClass("com.doview.androidmods.platform.ModsAccessibilityService")
                .getDeclaredField("active");
            active.setAccessible(true);
            Context service = (Context) active.get(null);
            if (service == null) throw new IllegalStateException();
            Context context = service.getApplicationContext();
            stage = "local clip report setup";
            File detailDirectory = null;
            if (detailReport != null) {
                if (!detailReport.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}-galaxy-[a-z0-9-]{1,54}-aggregate")) {
                    throw new IllegalArgumentException();
                }
                detailDirectory = new File(context.getFilesDir(), "dictation-evals");
                if (!detailDirectory.isDirectory() && !detailDirectory.mkdir()) throw new IllegalStateException();
                if (new File(detailDirectory, detailReport + ".json").exists() ||
                    new File(detailDirectory, detailReport + ".clips.json").exists()) {
                    throw new IllegalStateException();
                }
            }
            stage = "configured file provider";
            Object stores = call(context, "getSettings");
            Object provider = call(call(stores, "getProvider"), "read");
            String endpoint = (String) call(provider, "getEndpoint");
            if (!compareGroq && !"api.openai.com".equals(android.net.Uri.parse(endpoint).getHost())) {
                throw new IllegalStateException();
            }
            String token = (String) call(provider, "getToken");
            if (!(Boolean) call(provider, "getReady") || (!compareGroq && token.trim().isEmpty())) {
                throw new IllegalStateException();
            }
            stage = "candidate provider";
            Object candidate;
            if (compareGroq) {
                candidate = call(stores, "readGroq");
            } else if (compareGpt) {
                candidate = provider.getClass().getConstructor(String.class, String.class, String.class)
                    .newInstance(endpoint, "gpt-transcribe", token);
            } else {
                candidate = null;
            }
            if (candidate != null && !(Boolean) call(candidate, "getReady")) throw new IllegalStateException();
            stage = "dictation settings";
            Object configFlow = call(context, "getConfig");
            Object config = app.loadClass("kotlinx.coroutines.flow.StateFlow")
                .getMethod("getValue").invoke(configFlow);
            Object settings = call(config, "getDictation");
            if (candidate == null && replaySpeedOverride == null) {
                try {
                    replaySpeed = Math.max(1, Math.min(2, (Integer) call(settings, "getLiveReplaySpeed")));
                } catch (NoSuchMethodException ignored) {
                    // Older Android Mods builds use the default 1× speed.
                }
            }
            String language = (String) call(settings, "getLanguage");
            String vocabulary = (String) call(settings, "getVocabulary");
            List<String> keywords = vocabulary.trim().isEmpty() ? Collections.emptyList() :
                Arrays.asList(vocabulary.trim().split("[\\n,;]+"));
            if (keywords.size() > 64) keywords = new ArrayList<>(keywords.subList(0, 64));
            final List<String> hints = keywords;

            stage = "history";
            List<Clip> clips = new ArrayList<>();
            int rows = 0;
            int missing = 0;
            int invalidReference = 0;
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(context.getDatabasePath("mods-dictation-history.db")
                .getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
                String query = "SELECT text,audio,failed FROM HistoryEntry ORDER BY id";
                if (historyRows > 0) query += " LIMIT " + historyRows;
                try (Cursor cursor = db.rawQuery(query, null)) {
                    while (cursor.moveToNext()) {
                        rows++;
                        String text = cursor.getString(0);
                        String[] reference = tokens(text);
                        if (cursor.getInt(2) != 0 || reference.length == 0) {
                            invalidReference++;
                            continue;
                        }
                        File audio = audioFile(context, cursor.getString(1));
                        if (audio == null) {
                            missing++;
                            continue;
                        }
                        clips.add(new Clip(audio, reference, detailReport == null ? null : text));
                    }
                }
            }
            final int eligible = clips.size();
            if (limit < clips.size()) {
                clips.sort(Comparator.comparingLong(clip -> clip.file.length()));
                List<Clip> sample = new ArrayList<>();
                for (int i = 0; i < limit; i++) {
                    sample.add(clips.get((int) ((2L * i + 1) * clips.size() / (2L * limit))));
                }
                clips = sample;
            }
            Bundle inventory = new Bundle();
            inventory.putString("inventory", "rows=" + rows + " eligible=" + eligible + " replaying=" + clips.size()
                + " missing_audio=" + missing + " invalid_reference=" + invalidReference);
            sendStatus(1, inventory);

            stage = "baseline client";
            Object baseline = baselineClient();
            stage = "transcription";
            ExecutorCompletionService<Score> jobs = new ExecutorCompletionService<>(executor);
            for (int index = 0; index < clips.size(); index++) {
                Clip clip = clips.get(index);
                int number = index + 1;
                Callable<Score> task = () -> score(number, clip, baseline, provider, candidate, token, settings, hints, language);
                jobs.submit(task);
            }
            List<Score> results = new ArrayList<>();
            for (int i = 0; i < clips.size(); i++) {
                results.add(jobs.take().get());
                if (results.size() % 10 == 0) {
                    Bundle progress = new Bundle();
                    progress.putString("progress", results.size() + "/" + clips.size());
                    sendStatus(1, progress);
                }
            }
            boolean fileComparison = candidate != null;
            JSONObject report = summarize(results, fileComparison, compareGroq);
            report.put("history_rows", rows);
            report.put("eligible_clips", eligible);
            report.put("attempted_clips", clips.size());
            report.put("missing_audio_rows", missing);
            report.put("invalid_reference_rows", invalidReference);
            report.put("batch_model", call(provider, "getModel"));
            report.put("workers", workers);
            if (fileComparison) {
                report.put("comparison_mode", "file");
                report.put("candidate_provider", compareGroq ? "Groq" : "GPT-Transcribe");
                report.put("candidate_model", call(candidate, "getModel"));
            } else {
                report.put("live_model", "gpt-live-transcribe");
                report.put("live_delay", "low");
                report.put("replay_speed", replaySpeed);
                report.put("observe_late_completions", observeLateCompletions);
                report.put("keyword_hints", hints.size());
            }
            if (detailDirectory != null) {
                stage = "saving clip report";
                report.put("run_label", compareGroq ? "Groq Turbo clip review"
                    : compareGpt ? "GPT-Transcribe clip review" : "Live clip review");
                report.put("saved_at_epoch_ms", System.currentTimeMillis());
                results.sort(Comparator.comparingInt(score -> score.number));
                JSONArray details = new JSONArray();
                for (Score score : results) details.put(score.details());
                writeLocalJson(detailDirectory, detailReport + ".clips.json", details.toString());
                writeLocalJson(detailDirectory, detailReport + ".json", report.toString());
            }
            Bundle output = new Bundle();
            output.putString("aggregate", report.toString());
            finish(Activity.RESULT_OK, output);
        } catch (Throwable error) {
            Bundle safe = new Bundle();
            safe.putString("failure", stage + "/" + error.getClass().getSimpleName());
            finish(Activity.RESULT_CANCELED, safe);
        } finally {
            executor.shutdownNow();
        }
    }

    private Object baselineClient() throws Exception {
        Class<?> type = app.loadClass("com.doview.androidmods.dictation.Transcriber");
        try {
            return type.getConstructor().newInstance();
        } catch (NoSuchMethodException ignored) {
            return type.getConstructor(app.loadClass("okhttp3.OkHttpClient"), int.class,
                    app.loadClass("kotlin.jvm.internal.DefaultConstructorMarker"))
                .newInstance(null, 1, null);
        }
    }

    private Score score(int number, Clip clip, Object transcriber, Object provider, Object candidate, String token, Object settings,
                        List<String> hints, String language) {
        Score score = new Score(number, clip.reference.length, clip.text);
        float[] audio;
        try {
            audio = decode16k(clip.file);
            score.audioSeconds = audio.length / 16000.0;
        } catch (Exception e) {
            score.failure = "decode";
            return score;
        }
        try {
            long start = SystemClock.elapsedRealtime();
            String output = transcribeFile(transcriber, provider, clip.file, settings);
            score.batchMs = SystemClock.elapsedRealtime() - start;
            score.batch = edits(clip.reference, tokens(output));
            if (detailReport != null) score.batchText = output;
        } catch (Exception error) {
            score.batchFailure = failureReason(error);
        }
        if (candidate != null) {
            try {
                long start = SystemClock.elapsedRealtime();
                String output = transcribeFile(transcriber, candidate, clip.file, settings);
                score.liveMs = SystemClock.elapsedRealtime() - start;
                score.live = edits(clip.reference, tokens(output));
                if (detailReport != null) score.liveText = output;
            } catch (Exception error) {
                score.liveFailure = failureReason(error);
            }
            return score;
        }
        try {
            Class<?> liveType = app.loadClass("com.doview.androidmods.actions.LiveCommandTranscript");
            Object live = liveType.getConstructor(String.class, List.class, String.class).newInstance(token, hints, language);
            try {
                Object converter = app.loadClass("com.doview.androidmods.actions.Pcm16To24").getConstructor().newInstance();
                Method convert = converter.getClass().getMethod("convert", short[].class);
                Method append = liveType.getMethod("append", byte[].class, int.class);
                long replayStarted = SystemClock.elapsedRealtime();
                for (int offset = 0; offset < audio.length; offset += FRAME) {
                    short[] samples = new short[Math.min(FRAME, audio.length - offset)];
                    for (int i = 0; i < samples.length; i++) {
                        float value = Math.max(-1f, Math.min(32767f / 32768f, audio[offset + i]));
                        samples[i] = (short) Math.round(value * 32768);
                    }
                    byte[] bytes = (byte[]) convert.invoke(converter, (Object) samples);
                    append.invoke(live, bytes, bytes.length);
                    long target = replayStarted + (offset + samples.length) / (16 * replaySpeed);
                    long delay = target - SystemClock.elapsedRealtime();
                    if (delay > 0) Thread.sleep(delay);
                }
                int samples = (int) call(converter, "getOutputSamples");
                long commit = SystemClock.elapsedRealtime();
                String output = observeLateCompletions ? waitForLive(live, samples)
                    : (String) suspend(live, "finish", new Class<?>[]{int.class}, samples);
                score.liveMs = SystemClock.elapsedRealtime() - commit;
                score.live = edits(clip.reference, tokens(output));
                if (detailReport != null) score.liveText = output;
            } finally {
                ((AutoCloseable) live).close();
            }
        } catch (Exception error) {
            score.liveFailure = failureReason(error);
        }
        return score;
    }

    private String transcribeFile(Object transcriber, Object provider, File file, Object settings) throws Exception {
        return (String) suspend(transcriber, "transcribe",
            new Class<?>[]{provider.getClass(), File.class, settings.getClass()}, provider, file, settings);
    }

    private static void writeLocalJson(File directory, String filename, String json) throws Exception {
        File pending = File.createTempFile("eval-", ".tmp", directory);
        try {
            try (FileOutputStream output = new FileOutputStream(pending)) {
                output.write(json.getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            if (!pending.renameTo(new File(directory, filename))) throw new IllegalStateException();
        } finally {
            pending.delete();
        }
    }

    private String waitForLive(Object stream, int samples) throws Exception {
        if (samples < 2400) return "";
        Field socketField = stream.getClass().getDeclaredField("socket");
        socketField.setAccessible(true);
        Object socket = socketField.get(stream);
        Method send = app.loadClass("okhttp3.WebSocket").getMethod("send", String.class);
        send.invoke(socket, "{\"type\":\"input_audio_buffer.commit\"}");
        Field textField = stream.getClass().getDeclaredField("transcript");
        textField.setAccessible(true);
        return (String) awaitCall(app.loadClass("kotlinx.coroutines.Deferred"),
            textField.get(stream), "await", 35, new Class<?>[0]);
    }

    private static String failureReason(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        String detail = String.valueOf(cause.getMessage());
        java.util.regex.Matcher status = java.util.regex.Pattern.compile("\\bHTTP ([1-5][0-9]{2})\\b").matcher(detail);
        if (status.find()) return "http_" + status.group(1);
        if (detail.contains("timed out")) return "timeout";
        if (detail.contains("could not be reached") || detail.contains("disconnected")) return "network";
        if (detail.contains("could not transcribe")) return "stream_error";
        if (detail.contains("Voice command is too long")) return "transcript_limit";
        return cause.getClass().getSimpleName();
    }

    private static File audioFile(Context context, String ref) {
        if (ref == null) return null;
        String[] parts = ref.split("/", -1);
        if (parts.length != 2 || !parts[1].matches("[a-zA-Z0-9._-]+")) return null;
        String dir;
        if (parts[0].equals("new")) dir = "mods-history-audio";
        else if (parts[0].equals("legacy")) dir = "dictate_history";
        else return null;
        File file = new File(new File(context.getFilesDir(), dir), parts[1]);
        return file.isFile() && file.length() > 0 ? file : null;
    }

    private float[] decode16k(File file) throws Exception {
        // Reuse the app decoder when present. Lean debug builds can strip it.
        try {
            Class<?> decoder = app.loadClass("dev.patrickgold.florisboard.dictate.audio.AudioDecode");
            return (float[]) decoder.getMethod("decodeToMono16k", File.class).invoke(decoder.getField("INSTANCE").get(null), file);
        } catch (ClassNotFoundException ignored) {
            return decodeRetainedAac(file);
        }
    }

    private static float[] decodeRetainedAac(File file) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(file.getPath());
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat candidate = extractor.getTrackFormat(i);
                if (candidate.getString(MediaFormat.KEY_MIME).startsWith("audio/")) {
                    format = candidate;
                    extractor.selectTrack(i);
                    break;
                }
            }
            if (format == null) throw new IllegalArgumentException();
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            boolean inputDone = false;
            boolean outputDone = false;
            long deadline = SystemClock.elapsedRealtime() + 45_000;
            while (!outputDone && SystemClock.elapsedRealtime() < deadline) {
                if (!inputDone) {
                    int index = codec.dequeueInputBuffer(10_000);
                    if (index >= 0) {
                        int read = extractor.readSampleData(codec.getInputBuffer(index), 0);
                        if (read < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(index, 0, read, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int index = codec.dequeueOutputBuffer(info, 10_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat output = codec.getOutputFormat();
                    rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                } else if (index >= 0) {
                    ByteBuffer buffer = codec.getOutputBuffer(index);
                    if (info.size > 0) {
                        buffer.position(info.offset);
                        byte[] bytes = new byte[info.size];
                        buffer.get(bytes);
                        pcm.write(bytes);
                    }
                    codec.releaseOutputBuffer(index, false);
                    outputDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                }
            }
            if (!outputDone || pcm.size() == 0) throw new IllegalStateException();
            ByteBuffer raw = ByteBuffer.wrap(pcm.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
            float[] source = new float[raw.remaining() / (2 * channels)];
            for (int i = 0; i < source.length; i++) {
                int value = 0;
                for (int c = 0; c < channels; c++) value += raw.getShort();
                source[i] = value / (channels * 32768f);
            }
            if (rate == 16000) return source;
            float[] adjusted = new float[(int) ((long) source.length * 16000 / rate)];
            for (int i = 0; i < adjusted.length; i++) {
                double location = (double) i * rate / 16000;
                int left = (int) location;
                double weight = location - left;
                adjusted[i] = (float) (source[left] * (1 - weight) + source[Math.min(left + 1, source.length - 1)] * weight);
            }
            return adjusted;
        } finally {
            if (codec != null) codec.release();
            extractor.release();
        }
    }

    private static Object call(Object receiver, String method) throws Exception {
        return receiver.getClass().getMethod(method).invoke(receiver);
    }

    private Object suspend(Object receiver, String method, Class<?>[] signature, Object... args) throws Exception {
        return awaitCall(receiver.getClass(), receiver, method, 125, signature, args);
    }

    private Object awaitCall(Class<?> owner, Object receiver, String method, int timeout,
                             Class<?>[] signature, Object... args) throws Exception {
        Class<?> continuation = app.loadClass("kotlin.coroutines.Continuation");
        Class<?>[] parameters = Arrays.copyOf(signature, signature.length + 1);
        parameters[signature.length] = continuation;
        Object[] arguments = Arrays.copyOf(args, args.length + 1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Object> resumed = new AtomicReference<>();
        Object context = app.loadClass("kotlin.coroutines.EmptyCoroutineContext").getField("INSTANCE").get(null);
        arguments[args.length] = Proxy.newProxyInstance(app, new Class<?>[]{continuation}, (proxy, called, values) -> {
            if (called.getName().equals("getContext")) return context;
            if (called.getName().equals("resumeWith")) {
                resumed.set(values[0]);
                done.countDown();
            }
            return null;
        });
        Object result = owner.getMethod(method, parameters).invoke(receiver, arguments);
        if (result instanceof Enum && ((Enum<?>) result).name().equals("COROUTINE_SUSPENDED")) {
            if (!done.await(timeout, TimeUnit.SECONDS)) throw new java.io.IOException("Eval timed out");
            result = resumed.get();
        }
        if (result != null && result.getClass().getName().equals("kotlin.Result$Failure")) {
            Field exception = result.getClass().getDeclaredField("exception");
            exception.setAccessible(true);
            throw new Exception((Throwable) exception.get(result));
        }
        return result;
    }

    private static String[] tokens(String text) {
        if (text == null) return new String[0];
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
            .replaceAll("[^\\p{L}\\p{N}\\p{M}]+", " ").trim();
        return normalized.isEmpty() ? new String[0] : normalized.split(" +");
    }

    private static int edits(String[] a, String[] b) {
        int[] previous = new int[b.length + 1];
        int[] current = new int[b.length + 1];
        for (int j = 0; j <= b.length; j++) previous[j] = j;
        for (int i = 1; i <= a.length; i++) {
            current[0] = i;
            for (int j = 1; j <= b.length; j++) {
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1),
                    previous[j - 1] + (a[i - 1].equals(b[j - 1]) ? 0 : 1));
            }
            int[] swap = current;
            current = previous;
            previous = swap;
        }
        return previous[b.length];
    }

    private static JSONObject summarize(List<Score> results, boolean fileComparison, boolean groq) throws Exception {
        JSONObject json = new JSONObject();
        String candidate = fileComparison ? "candidate" : "live";
        String latency = candidate + (fileComparison ? "_post_stop" : "_post_commit");
        long words = 0, batch = 0, live = 0;
        int paired = 0, wins = 0, ties = 0, losses = 0, batchExact = 0, liveExact = 0;
        int decodeFailure = 0, baselineFailure = 0, liveFailure = 0;
        int lateLive = 0;
        Map<String, Integer> batchErrors = new TreeMap<>(), liveErrors = new TreeMap<>();
        int shortClips = 0, mediumClips = 0, longClips = 0;
        long[] durationWords = new long[3], durationBatch = new long[3], durationLive = new long[3];
        double seconds = 0;
        double candidateBillableSeconds = 0;
        List<Long> batchTimes = new ArrayList<>(), liveTimes = new ArrayList<>();
        for (Score score : results) {
            seconds += score.audioSeconds;
            if ("decode".equals(score.failure)) { decodeFailure++; continue; }
            if (fileComparison) candidateBillableSeconds += Math.max(groq ? 10 : 0, score.audioSeconds);
            if (score.batch < 0) baselineFailure++;
            if (score.live < 0) liveFailure++;
            if (score.live >= 0 && score.liveMs > 8000) lateLive++;
            if (score.batchFailure != null) batchErrors.merge(score.batchFailure, 1, Integer::sum);
            if (score.liveFailure != null) liveErrors.merge(score.liveFailure, 1, Integer::sum);
            if (score.batch < 0 || score.live < 0) continue;
            paired++;
            words += score.words;
            batch += score.batch;
            live += score.live;
            if (score.live < score.batch) wins++;
            else if (score.live == score.batch) ties++;
            else losses++;
            if (score.batch == 0) batchExact++;
            if (score.live == 0) liveExact++;
            int group;
            if (score.audioSeconds < 5) { group = 0; shortClips++; }
            else if (score.audioSeconds < 15) { group = 1; mediumClips++; }
            else { group = 2; longClips++; }
            durationWords[group] += score.words;
            durationBatch[group] += score.batch;
            durationLive[group] += score.live;
            batchTimes.add(score.batchMs);
            liveTimes.add(score.liveMs);
        }
        json.put("paired_clips", paired).put("reference_words", words).put("audio_seconds", Math.round(seconds))
            .put("batch_edits", batch).put(candidate + "_edits", live)
            .put(candidate + "_wins", wins).put("ties", ties).put(candidate + "_losses", losses)
            .put("batch_exact", batchExact).put(candidate + "_exact", liveExact)
            .put("decode_failures", decodeFailure).put("batch_failures", baselineFailure).put(candidate + "_failures", liveFailure)
            .put("batch_failure_reasons", new JSONObject(batchErrors)).put(candidate + "_failure_reasons", new JSONObject(liveErrors))
            .put("batch_post_stop_p50_ms", percentile(batchTimes, .5)).put("batch_post_stop_p95_ms", percentile(batchTimes, .95))
            .put(latency + "_p50_ms", percentile(liveTimes, .5)).put(latency + "_p95_ms", percentile(liveTimes, .95))
            .put("under_5s", stratum(shortClips, durationWords[0], durationBatch[0], durationLive[0], candidate))
            .put("5_to_under_15s", stratum(mediumClips, durationWords[1], durationBatch[1], durationLive[1], candidate))
            .put("at_least_15s", stratum(longClips, durationWords[2], durationBatch[2], durationLive[2], candidate));
        if (fileComparison) json.put("candidate_billable_audio_seconds", candidateBillableSeconds);
        else json.put("live_completions_after_8s", lateLive);
        return json;
    }

    private static JSONObject stratum(int clips, long words, long batch, long live, String candidate) throws Exception {
        return new JSONObject().put("clips", clips).put("words", words)
            .put("batch_edits", batch).put(candidate + "_edits", live);
    }

    private static long percentile(List<Long> values, double percentile) {
        if (values.isEmpty()) return -1;
        Collections.sort(values);
        return values.get((int) Math.ceil(values.size() * percentile) - 1);
    }

    private static final class Clip {
        final File file;
        final String[] reference;
        final String text;
        Clip(File file, String[] reference, String text) {
            this.file = file;
            this.reference = reference;
            this.text = text;
        }
    }

    private static final class Score {
        final int number;
        final int words;
        final String reference;
        int batch = -1, live = -1;
        long batchMs, liveMs;
        double audioSeconds;
        String failure;
        String batchFailure;
        String liveFailure;
        String batchText, liveText;

        Score(int number, int words, String reference) {
            this.number = number;
            this.words = words;
            this.reference = reference;
        }

        JSONObject details() throws Exception {
            return new JSONObject().put("number", number)
                .put("audioMs", Math.round(audioSeconds * 1000)).put("reference", reference)
                .put("failure", failure)
                .put("batch", attempt(batch, batchMs, batchText, batchFailure))
                .put("candidate", attempt(live, liveMs, liveText, liveFailure));
        }

        private static JSONObject attempt(int edits, long waitMs, String text, String failure) throws Exception {
            if (edits < 0) return new JSONObject().put("failure", failure);
            return new JSONObject().put("edits", edits).put("waitMs", waitMs).put("text", text);
        }
    }
}
