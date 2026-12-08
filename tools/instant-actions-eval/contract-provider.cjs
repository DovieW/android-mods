const fs = require('node:fs');
const path = require('node:path');

module.exports = class InstantActionsContractProvider {
  constructor() {
    const reportPath = process.env.MODS_ACTION_EVAL_REPORT ?? path.join(__dirname, 'results', 'latest-local.json');
    const report = JSON.parse(fs.readFileSync(reportPath, 'utf8'));
    this.checks = new Map(report.checks.map(check => [check.id, check]));
  }

  id() {
    return 'android-mods:instant-actions-local';
  }

  async callApi(caseId) {
    const check = this.checks.get(caseId);
    return check ? { output: check } : { error: `Unknown local check ${caseId}` };
  }
};
