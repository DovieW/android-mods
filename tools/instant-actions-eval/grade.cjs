exports.grade = function grade(output) {
  const { expected, actual, type } = output;
  let failures;
  if (type === 'local policy') {
    failures = Object.keys(expected).filter(key => expected[key] !== actual[key]);
  } else {
    failures = ['kind', 'domain', 'action', 'asked']
      .filter(key => expected[key] != null && expected[key] !== actual[key]);
    const text = String(actual.content ?? '').trim();
    if (expected.exact != null && expected.exact !== text) failures.push('exact content');
    const normalized = text.toLowerCase();
    const includes = expected.contains.every(term => normalized.includes(term.toLowerCase()));
    const excludes = expected.excludes.every(term => !normalized.includes(term.toLowerCase()));
    if (!includes) failures.push('required content');
    if (!excludes) failures.push('excluded content');
    const question = String(actual.question ?? '').toLowerCase();
    if (expected.questionContains?.some(term => !question.includes(term.toLowerCase()))) failures.push('required question text');
    if (expected.questionExcludes?.some(term => question.includes(term.toLowerCase()))) failures.push('excluded question text');
  }
  const pass = failures.length === 0;
  return { pass, score: Number(pass), reason: pass ? type : `Mismatched ${failures.join(', ')}` };
};
