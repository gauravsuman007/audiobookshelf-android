#!/usr/bin/env python3
"""Builds app/src/main/assets/i18n/<language>.json: English interface phrase -> translation.

Usage: tools/translations.py <audiobookshelf-app checkout> <audiobookshelf checkout>
Phrases the official (GPL-3.0) projects already translate are taken from them; tools/extra-phrases.tsv
adds phrases they lack for a few widely used languages.
"""
import glob, json, os, re, sys

app, server = sys.argv[1] + '/strings/', sys.argv[2] + '/client/strings/'
phrases = set()
for path in glob.glob('app/src/main/kotlin/org/abs/app/**/*.kt', recursive=True):
    for line in open(path):
        if line.startswith('import') or 'Log.' in line:
            continue
        for match in re.finditer(r'"((?:[^"\\$\n])*)"', line):
            text = match.group(1)
            if re.match(r'[A-Z]', text) and re.search(r'[a-z]', text) and not text.startswith(('SELECT ', 'DELETE ', 'Label', 'Button', 'Header', 'Message')):
                phrases.add(text)

def norm(text):
    return text.strip().rstrip('.:').lower()

extra = [line.rstrip('\n').split('\t') for line in open('tools/extra-phrases.tsv') if line.strip()]
header, rows = extra[0], extra[1:]
phrases.update(row[0] for row in rows)
out = 'app/src/main/assets/i18n/'
os.makedirs(out, exist_ok=True)
for name in sorted(os.listdir(app)):
    language = name[:-5]
    if language == 'en-us':
        continue
    table = {}
    for folder in (server, app):
        if not os.path.exists(folder + name):
            continue
        english, translated = json.load(open(folder + 'en-us.json')), json.load(open(folder + name))
        index = {norm(value): key for key, value in english.items()}
        for phrase in phrases:
            value = translated.get(index.get(norm(phrase), ''))
            if value:
                table[phrase] = value if phrase.endswith(('.', ':')) else value.rstrip('.:。：')
    if language in header:
        column = header.index(language)
        for row in rows:
            assert len(row) == len(header), row
            table.setdefault(row[0], row[column])
    if table:
        with open(out + name, 'w') as file:
            json.dump(table, file, ensure_ascii=False, indent=0, sort_keys=True)
        print(language, len(table), end='; ')
print('\nphrases in the app:', len(phrases))
