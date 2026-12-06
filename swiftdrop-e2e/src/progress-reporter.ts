import type { FullConfig, Reporter, Suite, TestCase, TestResult } from '@playwright/test/reporter';

/** One timestamped line when each project starts and finishes, so a long run can be followed from its log. */
export default class ProgressReporter implements Reporter {
  private total = new Map<string, number>();
  private done = new Map<string, Record<string, number>>();

  private say(msg: string) {
    process.stdout.write(`[progress ${new Date().toTimeString().slice(0, 8)}] ${msg}\n`);
  }

  onBegin(_config: FullConfig, suite: Suite) {
    for (const p of suite.suites) this.total.set(p.title, p.allTests().length);
    this.say(`run started: ${[...this.total].map(([p, n]) => `${p} ${n}`).join(', ')}`);
  }

  onTestBegin(test: TestCase) {
    const p = test.parent.project()?.name ?? '?';
    if (!this.done.has(p)) {
      this.done.set(p, {});
      this.say(`${p}: started (${this.total.get(p)} tests)`);
    }
  }

  onTestEnd(test: TestCase, result: TestResult) {
    const p = test.parent.project()?.name ?? '?';
    const c = this.done.get(p) ?? {};
    const outcome = test.outcome() === 'expected' && test.expectedStatus === 'failed' ? 'expected-fail' : result.status === 'passed' ? 'passed' : result.status;
    c[outcome] = (c[outcome] ?? 0) + 1;
    this.done.set(p, c);
    const n = Object.values(c).reduce((a, b) => a + b, 0);
    if (n === this.total.get(p)) this.say(`${p}: finished ${Object.entries(c).map(([k, v]) => `${v} ${k}`).join(', ')}`);
  }

  onEnd(result: { status: string }) {
    this.say(`run ended: ${result.status}`);
  }

  printsToStdio() {
    return true;
  }
}
