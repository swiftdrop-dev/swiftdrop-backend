import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

/** Static view of the backend: every controller endpoint and the SecurityConfig rule that matches it. */
export const REPO = fileURLToPath(new URL('../..', import.meta.url)).replace(/\/$/, '');
export interface Rule { method?: string; patterns: string[]; access: string }
export interface Endpoint { service: string; method: string; path: string; handler: string; file: string; rule: string; gateway: string }

const VERBS: Record<string, string> = { Get: 'GET', Post: 'POST', Put: 'PUT', Delete: 'DELETE', Patch: 'PATCH' };
const strs = (e = '') => [...e.matchAll(/"([^"]*)"/g)].map((m) => m[1]);
/** Removes Java comments but not comment-like text inside string literals (e.g. "/api/**"). */
function stripComments(s: string) {
  let out = '';
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (c === '"') { const j = s.indexOf('"', i + 1); out += s.slice(i, j + 1); i = j; }
    else if (c === '/' && s[i + 1] === '/') { const j = s.indexOf('\n', i); i = (j < 0 ? s.length : j) - 1; }
    else if (c === '/' && s[i + 1] === '*') { const j = s.indexOf('*/', i + 2); out += '\n'.repeat(s.slice(i, j).split('\n').length - 1); i = j + 1; }
    else out += c;
  }
  return out;
}

function javaFiles(dir: string): string[] {
  return readdirSync(dir).flatMap((n) => {
    const p = join(dir, n);
    if (n === 'test' || n === 'node_modules' || n === 'target') return [];
    return statSync(p).isDirectory() ? javaFiles(p) : p.endsWith('.java') ? [p] : [];
  });
}

/** Balanced-paren argument list starting at s[open] === '('. */
function args(s: string, open: number): [string, number] {
  let d = 0;
  for (let i = open; i < s.length; i++) {
    if (s[i] === '(') d++;
    else if (s[i] === ')' && --d === 0) return [s.slice(open + 1, i), i + 1];
    else if (s[i] === '"') i = s.indexOf('"', i + 1);
  }
  return [s.slice(open + 1), s.length];
}

function controllers(service: string, files: string[]) {
  const out: Omit<Endpoint, 'rule' | 'gateway'>[] = [];
  for (const f of files) {
    const raw = readFileSync(f, 'utf8');
    if (!/@(Rest)?Controller\b/.test(raw) || /GatewayProxyController/.test(f)) continue;
    const s = stripComments(raw);
    const ci = s.search(/\b(class|record)\s+\w+/);
    const head = s.slice(0, ci), body = s.slice(ci);
    const base = head.match(/@RequestMapping\s*\(/);
    const bases = base ? strs(args(head, head.indexOf('(', base.index!))[0].replace(/produces\s*=.*$/s, '')) : [''];
    const re = /@(Get|Post|Put|Delete|Patch|Request)Mapping\b/g;
    let m: RegExpExecArray | null;
    while ((m = re.exec(body))) {
      let a = '', end = m.index + m[0].length;
      if (body[end] === '(') [a, end] = args(body, end);
      let methods = m[1] === 'Request' ? [...a.matchAll(/RequestMethod\.(\w+)/g)].map((x) => x[1]) : [VERBS[m[1]]];
      if (!methods.length) methods = ['ANY'];
      const pv = a.match(/(?:^\s*|(?:value|path)\s*=\s*)(\{[^}]*\}|"[^"]*")/);
      const paths = pv ? strs(pv[1]) : [''];
      const sig = body.slice(end, body.indexOf('{', end)).replace(/@\w+(\((?:[^()]|\([^()]*\))*\))?/g, '');
      const handler = sig.match(/(\w+)\s*\(/)?.[1] ?? '?';
      const line = raw.slice(0, raw.indexOf(body.slice(m.index, m.index + 200))).split('\n').length;
      for (const b of bases) for (const p of paths) for (const meth of methods)
        out.push({ service, method: meth, path: (b + p) || '/', handler, file: `${relative(REPO, f)}:${line}` });
    }
  }
  return out;
}

/** Rules of each authorizeHttpRequests block, in order; securityMatcher limits a chain. */
function rules(files: string[]): { scope: string[]; rules: Rule[] }[] {
  const chains: { scope: string[]; rules: Rule[] }[] = [];
  for (const f of files) {
    const s = stripComments(readFileSync(f, 'utf8'));
    let at = 0;
    while ((at = s.indexOf('authorizeHttpRequests', at)) >= 0) {
      const [block, end] = args(s, s.indexOf('(', at));
      const before = s.slice(Math.max(0, s.lastIndexOf('SecurityFilterChain', at)), at);
      const sm = before.match(/securityMatcher\s*\(([^)]*)\)/);
      const out: Rule[] = [];
      const re = /\.(requestMatchers|anyRequest)\s*\(/g;
      let m: RegExpExecArray | null;
      while ((m = re.exec(block))) {
        const [a, e] = args(block, block.indexOf('(', m.index));
        const tail = block.slice(e).match(/^\s*\.\s*(permitAll|authenticated|denyAll|hasRole|hasAnyRole|hasAuthority|hasAnyAuthority|access)\s*\(/);
        if (!tail) continue;
        const [aa] = args(block, e + tail[0].length - 1);
        const who = tail[1] === 'hasRole' || tail[1] === 'hasAnyRole' ? strs(aa).join(', ')
          : tail[1] === 'hasAuthority' || tail[1] === 'hasAnyAuthority' ? strs(aa).join(', ') : tail[1] === 'access' ? 'custom' : tail[1];
        out.push({ method: a.match(/HttpMethod\.(\w+)/)?.[1], patterns: m[1] === 'anyRequest' ? ['/**'] : strs(a), access: who });
      }
      chains.push({ scope: sm ? strs(sm[1]) : ['/**'], rules: out });
      at = end;
    }
  }
  return chains;
}

export function antMatch(pattern: string, path: string) {
  const rx = pattern.replace(/[.+^$|()[\]\\]/g, '\\$&').replace(/\{[^}]+\}/g, '\u0001')
    .replace(/\/\*\*$/, '\u0002').replace(/\*\*/g, '\u0003').replace(/\*/g, '[^/]*')
    .replace(/\u0001/g, '[^/]+').replace(/\u0002/g, '(?:/.*)?').replace(/\u0003/g, '.*');
  return new RegExp(`^${rx}$`).test(path.replace(/\{[^}]+\}/g, 'x'));
}

function ruleFor(chains: ReturnType<typeof rules>, method: string, path: string) {
  const chain = chains.filter((c) => c.scope.some((p) => antMatch(p, path))).sort((a, b) => (a.scope[0] === '/**' ? 1 : 0) - (b.scope[0] === '/**' ? 1 : 0))[0];
  const r = chain?.rules.find((x) => (!x.method || x.method === method || method === 'ANY') && x.patterns.some((p) => antMatch(p, path)));
  return r ? r.access : chains.length ? 'no rule (default)' : 'no SecurityConfig';
}

/** Gateway routes: the ant patterns the proxy controller's @RequestMapping accepts. */
function gatewayRoutes(): string[] {
  const s = stripComments(readFileSync(join(REPO, 'api-gateway/src/main/java/com/swiftdrop/gateway/controller/GatewayProxyController.java'), 'utf8'));
  const m = s.match(/@RequestMapping\s*\(/);
  return m ? strs(args(s, s.indexOf('(', m.index!))[0]).filter((x) => x.startsWith('/')) : [];
}

export function scan(): Endpoint[] {
  const out: Endpoint[] = [];
  const svcDir = join(REPO, 'services');
  const roots: [string, string][] = readdirSync(svcDir).filter((n) => statSync(join(svcDir, n)).isDirectory()).map((n) => [n, join(svcDir, n)]);
  roots.push(['api-gateway', join(REPO, 'api-gateway')]);
  const gw = gatewayRoutes();
  for (const [service, dir] of roots) {
    const files = javaFiles(join(dir, 'src', 'main'));
    const chains = rules(files.filter((f) => /authorizeHttpRequests/.test(readFileSync(f, 'utf8'))));
    for (const e of controllers(service, files)) {
      const route = gw.some((p) => antMatch(p, e.path));
      out.push({ ...e, rule: ruleFor(chains, e.method, e.path),
        gateway: service === 'api-gateway' ? 'gateway' : e.path.startsWith('/internal/') ? 'no (internal)' : route ? 'yes' : 'no route' });
    }
  }
  return out;
}

