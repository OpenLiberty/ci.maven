#!/usr/bin/env python3
"""Builds and checks jenkins/it-groups.yaml (see jenkins/PARALLEL_IT_PLAN.md, Phase 2).

  it_groups.py generate [--windows-groups 4] [--linux-groups 6] [--dev-it-shards 4]
      Rewrites jenkins/it-groups.yaml from jenkins/it-durations.csv, jenkins/dev-it-class-durations.csv and the
      pomExcludes of the profiles in liberty-maven-plugin/pom.xml.
  it_groups.py check
      Fails when an IT directory (or a dev-it test class) is in no group or in two groups, when a group lists an
      IT that does not exist, when the excluded lists disagree with liberty-maven-plugin/pom.xml, or when ITs that
      share Maven coordinates are not in the same group.
  it_groups.py select --platform P --runtime R --java V
      Prints, per group, the -Dinvoker.test value, the dev-it class list and the ports. Used to try a run locally.

Needs Python 3 and PyYAML.
"""
import argparse
import collections
import csv
import json
import os
import re
import statistics
import sys
import xml.etree.ElementTree as ET

import yaml

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
IT_DIR = os.path.join(ROOT, 'liberty-maven-plugin', 'src', 'it')
POM = os.path.join(ROOT, 'liberty-maven-plugin', 'pom.xml')
GROUPS_FILE = os.path.join(ROOT, 'jenkins', 'it-groups.yaml')
DURATIONS = os.path.join(ROOT, 'jenkins', 'it-durations.csv')
DEV_IT_DURATIONS = os.path.join(ROOT, 'jenkins', 'dev-it-class-durations.csv')
DEV_IT_TESTS = os.path.join(IT_DIR, 'dev-it', 'src', 'test', 'java', 'net', 'wasdev', 'wlp', 'test', 'dev', 'it')

COMBOS = [('linux', 'ol'), ('linux', 'wlp'), ('windows', 'ol'), ('windows', 'wlp')]
# profile id -> (platform or None, runtime)
PROFILES = {'wlp-its': (None, 'wlp'), 'ol-its': (None, 'ol'),
            'windows-wlp-its': ('windows', 'wlp'), 'windows-ol-its': ('windows', 'ol')}
# Never run in CI (decision Q6); listed in every profile's pomExcludes.
NEVER = ['dev-container-it', 'feature-generator-it']
# Run only on Java 17+, in the separate invoker run that overrides pomExcludes with -Dinvoker.test.
JAVA17_PLUS = ['compile-jsp-source-17-it', 'compile-jsp-source-17-jakarta-it', 'springboot-3-tests',
               'springboot-4-tests', 'toolchain-java-warning-jvmoption-custom-file-it',
               'toolchain-java-warning-jvmoption-file-it', 'toolchain-java-warning-jvmoption-property-it']
# ITs that must share a group because they write the same ~/.m2 coordinates.
TOGETHER = [['kernel-install-feature-test', 'verify-user-feature-it'],
            ['alt-outputdir-it', 'loose-config-it'],
            ['basic-runtime-properties-dependency-mgmt-it', 'basic-runtime-properties-pom-override-it']]
# dev-it classes that install into ~/.m2 and must share a shard.
DEV_IT_TOGETHER = [['MultiModuleM2InstalledTest', 'MultiModuleRarPreInstalledTest', 'MultiModuleRarUpstreamTest',
                    'MultiModuleRunInstallEarTest', 'MultiModuleRunM2InstalledTest']]
DEFAULT_SECONDS = 60.0
PORTS = {'httpBase': 9080, 'httpsBase': 9443, 'debugBase': 7777, 'httpStep': 100, 'httpsStep': 100,
         # dev-it derives 7077, 8077 and 7778 from the debug port (-700, +300, +1), so a step of 100 would make
         # group k's 8077+100k collide with group k+3's debug port. A step of 10 cannot collide.
         'debugStep': 10}


def it_dirs():
    return sorted(d for d in os.listdir(IT_DIR)
                  if os.path.isfile(os.path.join(IT_DIR, d, 'pom.xml')) and d != 'setup')


def pom_excludes():
    """Effective pomExcludes per (platform, runtime): the last matching profile wins, as in Maven."""
    root = ET.parse(POM).getroot()
    ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
    found = {}
    for profile in root.findall('m:profiles/m:profile', ns):
        pid = profile.find('m:id', ns).text
        if pid in PROFILES:
            found[pid] = sorted(e.text.strip().rsplit('/', 1)[0]
                                for e in profile.iter('{http://maven.apache.org/POM/4.0.0}pomExclude'))
    result = {}
    for platform, runtime in COMBOS:
        ids = [p for p, (pl, rt) in PROFILES.items() if rt == runtime and pl in (None, platform)]
        chosen = 'windows-%s-its' % runtime if platform == 'windows' else '%s-its' % runtime
        assert chosen in ids and chosen in found, chosen
        result[(platform, runtime)] = found[chosen]
    return result


def medians():
    """Median seconds per IT and platform from the measured logs (successful runs only)."""
    data = collections.defaultdict(list)
    with open(DURATIONS) as f:
        for r in csv.DictReader(f):
            if r['result'] == 'SUCCESS' and r['invoker_stage'] in ('full-verification', 'java17plus'):
                data[(r['platform'], r['it'])].append(float(r['seconds']))
    return {k: statistics.median(v) for k, v in data.items()}


def seconds_for(med, platform, it, ratio):
    if (platform, it) in med:
        return med[(platform, it)]
    other = 'linux' if platform == 'windows' else 'windows'
    if (other, it) in med:
        return med[(other, it)] * (ratio if platform == 'windows' else 1 / ratio)
    return DEFAULT_SECONDS


def windows_to_linux_ratio(med):
    common = [(med[('windows', it)], med[('linux', it)]) for (p, it) in med if p == 'windows' and ('linux', it) in med]
    return sum(w for w, _ in common) / sum(l for _, l in common)


def pack(units, k):
    """Longest-processing-time packing. units: list of (name, seconds, members)."""
    bins = [{'seconds': 0.0, 'units': []} for _ in range(k)]
    for unit in sorted(units, key=lambda u: -u[1]):
        target = min(bins, key=lambda b: b['seconds'])
        target['units'].append(unit)
        target['seconds'] += unit[1]
    return sorted(bins, key=lambda b: -b['seconds'])


def dev_it_classes():
    return sorted(f[:-5] for f in os.listdir(DEV_IT_TESTS) if f.endswith('Test.java') and not f.startswith('Base'))


def dev_it_shards(n, scale):
    times = {}
    with open(DEV_IT_DURATIONS) as f:
        for r in csv.DictReader(f):
            times[r['class']] = float(r['seconds_macos_ol26']) * scale
    classes = dev_it_classes()
    grouped = {c for g in DEV_IT_TOGETHER for c in g}
    units = [(c, times.get(c, 0.0), [c]) for c in classes if c not in grouped]
    for g in DEV_IT_TOGETHER:
        units.append((g[0] + '+', sum(times.get(c, 0.0) for c in g), list(g)))
    return pack(units, n)


def build(args):
    med = medians()
    ratio = windows_to_linux_ratio(med)
    excludes = pom_excludes()
    its = it_dirs()
    out = {'version': 1, 'ports': PORTS, 'runOnce': ['setup'], 'never': NEVER, 'java17Plus': JAVA17_PLUS,
           'excluded': {'%s-%s' % c: [i for i in v if i not in NEVER and i not in JAVA17_PLUS]
                        for c, v in excludes.items()},
           'together': TOGETHER, 'platforms': {}}
    for platform, k in (('windows', args.windows_groups), ('linux', args.linux_groups)):
        combos = [c for c in COMBOS if c[0] == platform]
        # Java 17+ ITs are in every profile's pomExcludes but are scheduled explicitly (on Java 17+ only)
        runs_somewhere = [i for i in its if i not in NEVER
                          and (i in JAVA17_PLUS or any(i not in excludes[c] for c in combos))]
        grouped = {i for t in TOGETHER for i in t}
        units = []
        shards = []
        for i in runs_somewhere:
            if i == 'dev-it':
                scale = seconds_for(med, 'linux', 'dev-it', ratio) / sum(
                    float(r['seconds_macos_ol26']) for r in csv.DictReader(open(DEV_IT_DURATIONS)))
                shards = dev_it_shards(args.dev_it_shards, scale)
                for n, s in enumerate(shards):
                    units.append(('dev-it#%d' % n, s['seconds'], ['dev-it#%d' % n]))
            elif i not in grouped:
                units.append((i, seconds_for(med, platform, i, ratio), [i]))
        for t in TOGETHER:
            members = [i for i in t if i in runs_somewhere]
            if members:
                units.append((members[0] + '+', sum(seconds_for(med, platform, i, ratio) for i in members), members))
        groups = []
        for n, b in enumerate(pack(units, k)):
            group = {'name': '%s-%d' % (platform, n + 1), 'index': n, 'estimatedSeconds': round(b['seconds']),
                     'its': [], 'devItClasses': []}
            for _, _, members in sorted(b['units'], key=lambda u: -u[1]):
                for m in members:
                    if m.startswith('dev-it#'):
                        group['its'].append('dev-it')
                        group['devItClasses'] = sorted(c for u in shards[int(m.split('#')[1])]['units'] for c in u[2])
                    else:
                        group['its'].append(m)
            if not group['devItClasses']:
                del group['devItClasses']
            groups.append(group)
        out['platforms'][platform] = {'groups': groups}
    header = ('# Generated by jenkins/tools/it_groups.py; see jenkins/PARALLEL_IT_PLAN.md (Phase 2).\n'
              '# Edit the tool, not this file. Validate with jenkins/check-it-groups.sh.\n'
              '# Run from the pipeline: each group is one invoker run with -Dinvoker.test=<its> (minus the\n'
              '# excluded ITs for the platform/runtime/Java in use), -Ddev.it.classes=<devItClasses> and its own\n'
              '# ports: http = httpBase + index * httpStep, and so on.\n')
    with open(GROUPS_FILE, 'w') as f:
        f.write(header)
        yaml.safe_dump(out, f, sort_keys=False, default_flow_style=False, width=100)
    for platform, p in out['platforms'].items():
        print(platform, [(g['name'], g['estimatedSeconds']) for g in p['groups']])


def load():
    with open(GROUPS_FILE) as f:
        return yaml.safe_load(f)


def selected(cfg, platform, runtime, java):
    """Groups with the ITs that run for this combination."""
    skip = set(cfg['never']) | set(cfg['excluded']['%s-%s' % (platform, runtime)])
    if int(java) < 17:
        skip |= set(cfg['java17Plus'])
    groups = []
    for g in cfg['platforms'][platform]['groups']:
        its = [i for i in g['its'] if i not in skip]
        if its:
            groups.append(dict(g, its=its))
    return groups


def ports(cfg, index):
    p = cfg['ports']
    return {'http': p['httpBase'] + index * p['httpStep'], 'https': p['httpsBase'] + index * p['httpsStep'],
            'debug': p['debugBase'] + index * p['debugStep']}


def check(_):
    cfg = load()
    errors = []
    its = set(it_dirs())
    excludes = pom_excludes()
    for c, v in excludes.items():
        listed = set(cfg['excluded']['%s-%s' % c]) | set(cfg['never']) | set(cfg['java17Plus'])
        if set(v) != listed:
            errors.append('%s-%s: pomExcludes differ from it-groups.yaml: only in pom %s, only in yaml %s'
                          % (c + (sorted(set(v) - listed), sorted(listed - set(v)))))
    for name in set(cfg['never']) | set(cfg['java17Plus']):
        if name not in its:
            errors.append('unknown IT in never/java17Plus: ' + name)
    for platform in ('linux', 'windows'):
        placed = collections.Counter(i for g in cfg['platforms'][platform]['groups'] for i in g['its'])
        for i, n in placed.items():
            if n > 1 and i != 'dev-it':
                errors.append('%s: %s is in %d groups' % (platform, i, n))
            if i not in its:
                errors.append('%s: group lists unknown IT %s' % (platform, i))
        for runtime in ('ol', 'wlp'):
            for java in (8, 17, 25):
                expected = (its - set(cfg['never']) - set(cfg['excluded']['%s-%s' % (platform, runtime)])
                            - (set(cfg['java17Plus']) if java < 17 else set()))
                # the excluded list is what the profile excludes besides never/java17Plus, so on Java 17+ the
                # Java 17+ ITs are expected
                actual = {i for g in selected(cfg, platform, runtime, java) for i in g['its']}
                for i in sorted(expected - actual):
                    errors.append('%s/%s/java%d: %s is in no group' % (platform, runtime, java, i))
                for i in sorted(actual - expected):
                    errors.append('%s/%s/java%d: %s is scheduled but excluded' % (platform, runtime, java, i))
        for t in cfg['together']:
            homes = {g['name'] for g in cfg['platforms'][platform]['groups'] if set(t) & set(g['its'])}
            if len(homes) > 1:
                errors.append('%s: %s share ~/.m2 coordinates but are in groups %s' % (platform, t, sorted(homes)))
        shards = [g.get('devItClasses', []) for g in cfg['platforms'][platform]['groups'] if 'dev-it' in g['its']]
        if shards:
            placed_classes = collections.Counter(c for s in shards for c in s)
            for c in dev_it_classes():
                if placed_classes[c] != 1:
                    errors.append('%s: dev-it class %s is in %d shards' % (platform, c, placed_classes[c]))
            for c in placed_classes:
                if c not in dev_it_classes():
                    errors.append('%s: unknown dev-it class %s' % (platform, c))
            for t in DEV_IT_TOGETHER:
                homes = [i for i, s in enumerate(shards) if set(t) & set(s)]
                if len(homes) > 1:
                    errors.append('%s: dev-it classes %s must share a shard' % (platform, t))
            for g in cfg['platforms'][platform]['groups']:
                if 'dev-it' in g['its'] and not g.get('devItClasses'):
                    errors.append('%s: group %s runs dev-it without a class list' % (platform, g['name']))
    # ITs with the same Maven coordinates install over each other in ~/.m2
    coords = collections.defaultdict(set)
    for it in its:
        for root, dirs, files in os.walk(os.path.join(IT_DIR, it)):
            if any(x in root for x in ('/src', '/resources', '/target')):
                dirs[:] = []
                continue
            if 'pom.xml' in files:
                try:
                    r = ET.parse(os.path.join(root, 'pom.xml')).getroot()
                except ET.ParseError:
                    continue
                ns = {'m': 'http://maven.apache.org/POM/4.0.0'}

                def g(tag):
                    e = r.find('m:' + tag, ns)
                    if e is None:
                        e = r.find('m:parent/m:' + tag, ns)
                    return e.text.strip() if e is not None and e.text else None
                coords[(g('groupId'), g('artifactId'), g('version'))].add(it)
    for c, owners in coords.items():
        if len(owners) > 1:
            for platform in ('linux', 'windows'):
                homes = {g['name'] for g in cfg['platforms'][platform]['groups'] if owners & set(g['its'])}
                if len(homes) > 1:
                    errors.append('%s: %s share Maven coordinates %s but are in groups %s'
                                  % (platform, sorted(owners), c, sorted(homes)))
    if errors:
        print('\n'.join(sorted(set(errors))))
        sys.exit(1)
    for platform in ('linux', 'windows'):
        print('%s: %d groups, %d ITs' % (platform, len(cfg['platforms'][platform]['groups']),
                                         sum(len(g['its']) for g in cfg['platforms'][platform]['groups'])))
    print('it-groups.yaml is consistent.')


def select(args):
    cfg = load()
    out = []
    for g in selected(cfg, args.platform, args.runtime, args.java):
        out.append({'name': g['name'], 'ports': ports(cfg, g['index']),
                    'invokerTest': ','.join(g['its']), 'devItClasses': ','.join(g.get('devItClasses', [])),
                    'estimatedSeconds': g['estimatedSeconds']})
    print(json.dumps(out, indent=2))


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest='cmd', required=True)
    g = sub.add_parser('generate')
    g.add_argument('--windows-groups', type=int, default=4)
    g.add_argument('--linux-groups', type=int, default=6)
    g.add_argument('--dev-it-shards', type=int, default=4)
    g.set_defaults(fn=build)
    sub.add_parser('check').set_defaults(fn=check)
    s = sub.add_parser('select')
    s.add_argument('--platform', required=True, choices=['linux', 'windows'])
    s.add_argument('--runtime', required=True, choices=['ol', 'wlp'])
    s.add_argument('--java', required=True)
    s.set_defaults(fn=select)
    args = p.parse_args()
    args.fn(args)


if __name__ == '__main__':
    main()
