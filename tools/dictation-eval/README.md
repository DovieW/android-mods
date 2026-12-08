# Dictation model comparison

This eval reads Android Mods' dictation history on the device. It samples clips with saved references and replays each through the configured file transcription model and through `gpt-live-transcribe`. It uses the installed app's OpenAI credential and transcription clients. The report contains counts and timing summaries. Audio and transcripts stay on the device apart from the transcription API requests.

## Run

Use the same debug signing key that signed your installed Android Mods APK. Keep Android Mods' accessibility service connected. The eval attaches to its existing process so it can use the Android Keystore credential in place.

```sh
tools/dictation-eval/build.sh /tmp/dictation-history-eval.apk
adb -s "$ANDROID_SERIAL" install -t /tmp/dictation-history-eval.apk
adb -s "$ANDROID_SERIAL" shell am instrument -w -r --no-restart --no-logcat \
  com.doview.dictation.eval/.HistoryEval
adb -s "$ANDROID_SERIAL" uninstall com.doview.dictation.eval
```

The final `aggregate=` JSON can be saved under `results/`. The run uses two workers and the app's Live replay speed by default. Use `-e replay_speed 1` or `-e replay_speed 2` to override the speed for one eval. It caps each eval at ten recordings across the range of saved file sizes. That makes at most 20 model requests. Use `-e limit 5` for a smaller sample. API cost depends on the amount of audio submitted to each model.

To diagnose failures, pass `-e workers 2 -e replay_speed 1 -e limit 8 -e observe_late true` before the instrumentation component. This spreads the sample across recording sizes and gives the live model up to 35 seconds after commit. The report counts how many successful responses would have missed the app's eight-second deadline.

### Compare Groq Turbo with the configured file model

Save a Groq key in **Dictation → Transcription provider**. The evaluator reads it from the Android Keystore. It compares the configured provider and Groq on the same files, independently of the app's selected file provider.

```sh
adb -s "$ANDROID_SERIAL" shell am instrument -w -r --no-restart --no-logcat \
  -e candidate groq -e limit 10 -e workers 2 com.doview.dictation.eval/.HistoryEval
```

The cap is ten clips and two transcription requests per clip. Save the aggregate as `results/YYYY-MM-DD-galaxy-groq.json` and pass its path to Promptfoo. For the Groq estimate, add the greater of each file's duration and ten seconds before applying the per-hour rate. [Groq speech-to-text pricing](https://console.groq.com/docs/speech-to-text)

For additional run configurations, use `results/YYYY-MM-DD-galaxy-<name>-aggregate.json` for the aggregate. Android Mods bundles these summaries for the Evals run picker.

The comparison screen groups results by model and configuration. Replay speed, delay, wait limit, and vocabulary-hint count distinguish Live configurations. Set `batch_configuration`, `candidate_configuration`, or `live_configuration` in an aggregate to name other configurations. Use the same `sample_id` only for aggregates that replayed the same recordings. The app uses that ID to match complete results across separate runs.

Across all runs, word edit rate uses the total edits divided by the total reference words. Median wait is shown as the range of the saved run medians. Each run keeps its own paired results and billing estimates.

### Save a private clip review

Pass `-e detail_report YYYY-MM-DD-galaxy-<name>-aggregate` to save individual model outputs in the app's private files. The run appears under **Dictation → Evals → Clips**. Keep the `.clips.json` file on the phone. The command output still contains only the aggregate.

Use `-e candidate gpt-transcribe` to compare GPT-Transcribe with the configured OpenAI model. The existing OpenAI credential stays in the app. For a replay of an earlier sample, `-e history_rows 141` limits the input to the first 141 retained history rows before sampling. A fresh replay can still return different text or wait times.

## Grade with Promptfoo

Run from the repository root. Set `DICTATION_EVAL_REPORT` to the aggregate for the run you want to grade. Promptfoo reads the saved aggregates and [pricing snapshot](pricing.json) locally. It reports paired coverage and changes in word error for the full dataset and each duration group. The overall results include the published rates and a cost estimate for processing the full audio duration.

```sh
export DICTATION_EVAL_REPORT="$PWD/tools/dictation-eval/results/2026-12-07-galaxy-diagnostic.json"
PROMPTFOO_DISABLE_TELEMETRY=1 npx --yes promptfoo@0.127.0 eval \
  --safe-mode --no-cache --no-write \
  --config tools/dictation-eval/promptfooconfig.yaml \
  --output tools/dictation-eval/results/2026-12-07-galaxy-diagnostic.promptfoo.json
```

Promptfoo exits with status 100 if a grading assertion fails. Its JSON report is still written.

## Interpret the report

- Each paired clip has a saved transcript, readable audio, and a completed response from both models. The report counts rows without audio and records unsuccessful calls separately.
- Word error rate divides the total word edit distance by the number of reference words. Both sides use the same Unicode normalization, case folding, and punctuation removal. `live_wins` counts clips with fewer edits from the live model.
- References are the transcripts originally saved by the app. They can contain mistakes and may favor the batch model if it produced the original text. Treat the score as agreement with existing history.
- Batch timing starts when its file is submitted. Live timing starts when the simulated stream commits. Replay speed, parallel requests, network conditions, and AAC retention can affect measurements.
- The estimates cover transcription only. Actual charges depend on provider billing and the audio processed. Replay speed changes the time it takes to send audio. It leaves the original audio duration used in the estimate.
