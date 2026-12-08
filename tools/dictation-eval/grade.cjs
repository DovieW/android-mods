exports.coverage = function coverage(output) {
  const { clips, eligible_clips: eligible } = output;
  const pass = eligible > 0 && clips === eligible;
  return {
    pass,
    score: eligible > 0 ? clips / eligible : 0,
    reason: `${clips} of ${eligible} eligible clips had paired results.`,
  };
};

exports.compareAccuracy = function compareAccuracy(output) {
  const { word_edits: edits, baseline_edits: baseline, reference_words: words } = output;
  const rate = edits / words;
  const change = (edits - baseline) / words;
  const pass = edits <= baseline;
  return {
    pass,
    score: pass ? 1 : 0,
    namedScores: {
      word_error_rate: rate,
      word_error_rate_delta: change,
    },
    reason: `${edits} edits across ${words} reference words. WER ${(100 * rate).toFixed(2)}%, ${(100 * change).toFixed(2)} percentage points relative to batch.`,
  };
};
