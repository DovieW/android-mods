const fs = require('node:fs');
const path = require('node:path');
const pricing = require('./pricing.json');

module.exports = class AndroidReplayProvider {
  constructor(options) {
    this.mode = options.config.path;
    if (!['batch', 'live'].includes(this.mode)) {
      throw new Error('Select batch or live replay');
    }
    const report = process.env.DICTATION_EVAL_REPORT ??
      path.join(__dirname, 'results', '2026-12-07-galaxy-diagnostic.json');
    this.report = JSON.parse(fs.readFileSync(report, 'utf8'));
  }

  id() {
    const role = this.mode === 'live' && this.report.comparison_mode === 'file' ? 'candidate' : this.mode;
    return `android-replay:${role}`;
  }

  async callApi(_, context) {
    const report = this.report;
    const slice = context.vars.slice;
    const overall = slice === 'overall';
    const fileComparison = report.comparison_mode === 'file';
    const candidateKey = fileComparison ? 'candidate' : 'live';
    const modelKey = this.mode === 'batch' ? 'batch' : candidateKey;
    const stats = overall ? {
      clips: report.paired_clips,
      words: report.reference_words,
      batch_edits: report.batch_edits,
      word_edits: report[`${modelKey}_edits`],
    } : report[slice];
    if (!stats || stats.words <= 0) {
      return { error: `No paired reference words for ${slice}` };
    }

    const output = {
      model: report[`${modelKey}_model`],
      clips: stats.clips,
      eligible_clips: overall ? (report.attempted_clips ?? report.eligible_clips) : stats.clips,
      reference_words: stats.words,
      word_edits: overall ? stats.word_edits : stats[`${modelKey}_edits`],
      baseline_edits: stats.batch_edits,
    };

    if (overall) {
      const timer = modelKey === 'live' ? 'post_commit' : 'post_stop';
      output.post_stop_p50_ms = report[`${modelKey}_${timer}_p50_ms`];
      output.post_stop_p95_ms = report[`${modelKey}_${timer}_p95_ms`];
      const rate = pricing.usd_per_audio_minute[output.model];
      if (Number.isFinite(rate)) {
        output.usd_per_audio_minute = rate;
        output.pricing_checked_on = pricing.checked_on;
        if (Number.isFinite(report.audio_seconds)) {
          const billedSeconds = modelKey === 'candidate' ? report.candidate_billable_audio_seconds : report.audio_seconds;
          output.audio_seconds = report.audio_seconds;
          if (Number.isFinite(billedSeconds)) {
            output.estimated_replay_cost_usd = Number((billedSeconds * rate / 60).toFixed(6));
            output.cost_basis = output.model === 'whisper-large-v3-turbo'
              ? 'Full replayed audio with Groq’s 10-second minimum per file'
              : 'Full replayed audio duration at published OpenAI transcription rates';
          }
        }
      }
    }

    return { output };
  }
};
