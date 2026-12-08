# Instant Actions evals

The [case suite](cases.json) uses synthetic speech text. It tests how Android Mods interprets an action after transcription. Use **Dictation → Evals** for audio model comparisons.

## Run a model evaluation

Open **Instant Actions → Evals → Test cases** on your phone. Choose all action types or one category. Tap **Run model eval** to send synthetic text through the app’s production routing and resolution code using the configured OpenAI credential. The runner stops at 20 OpenAI requests. Use **Run remaining cases** to continue. **Runs** shows the bundled local checks and each saved phone run. Tap a run to filter its cases and inspect the expected and actual outputs.

The first cases exercise supported action types before additional scenarios. Cases check the first decision, the resolved action and arguments, and whether clarification happened where required. The evaluator stops at the action plan.

To investigate a failed run, open it under **Instant Actions → History** and tap **Evaluate this run**. Pick the expected outcome, and optionally attach a screenshot for this case. The eval uses the saved opening speech and full transcript with the current provider settings. Run the same case with and without the image to compare the results. The report is saved under **Evals → Runs**. Screenshots are held temporarily in memory.

| Category | Cases cover |
| --- | --- |
| Create a Todoist task | Titles, deadlines, project, priority, missing details, corrections, and language |
| Append a daily note | Preserving text and markup, missing content, corrections, and language |
| Search Obsidian | Search terms, quoted text, corrections, and missing queries |
| Open an Android app | Installed apps including Todoist and ChatGPT, ambiguous names, corrections, and quoted commands |
| Open Android settings | Six supported pages, paraphrases, corrections, and unavailable pages |
| Answer with AI | Interpreted questions, factual answers, clarification, ordinary dictation, and language |
| Dictation, cancellation, and incomplete speech | Literal prefixes, quoted commands, ordinary chat, cancellations, and partial utterances |

## Run local checks

Ordinary builds and unit tests skip the scripted eval replay. Pass `-PactionEvalResult` to replay deterministic phrase handling and routing contracts, then run Promptfoo to grade the report. The suite uses scripted responses and makes zero model requests.

```sh
./gradlew :app:testDebugUnitTest \
  --tests com.doview.androidmods.actions.InstantActionEvalTest \
  -PactionEvalResult="$PWD/tools/instant-actions-eval/results/latest-local.json"

tools/instant-actions-eval/grade.sh
```

The Promptfoo grader reads the local observations and compares them with the case expectations. Use `PROMPTFOO_BIN` to point to an existing installation. [Local results](results/latest-local.json) · [Promptfoo report](results/latest-local.promptfoo.json)

To replay a single scripted regression, pass its ID with `-PactionEvalCase` and choose a separate `-PactionEvalResult` file. For the calendar question regression, use `-PactionEvalCase=assistant-calendar-fallback`. Pass that result file to `grade.sh` to grade only that run in Promptfoo.

The app bundles compact observation reports named `*-local.json`. Save dated snapshots under that pattern to keep earlier local runs available when refreshing `latest-local.json`.

## Routing reliability

The routing-policy run covers 69 local checks. Eleven new contracts exercise the “Hey Mods” gate, dictation addressed to a coding agent, disagreements between opening and final transcripts, missing tool choices, and corrections after a follow-up. Production and replay share the final decision and follow-up policies. [Observations](results/routing-policy-local.json) · [Promptfoo results](results/routing-policy-local.promptfoo.json)

The scripted run used zero paid model requests. It measures what the app does given particular model outputs. The two synthetic cases `coding-agent-transit` and `coding-agent-chat` are separate live-model cases for testing whether the classifier recognizes the intended recipient in ChatGPT. Neither case includes private phone history.

## Add an action

When adding an action to the production enum, add its display name to the suite groups. Add a successful request and a boundary case that exercises a missing argument, quoted request, ambiguity, or cancellation. Add a routing contract fixture when the action introduces a new response shape or integration guard. Test corrections and follow-up answers where the action uses them.
