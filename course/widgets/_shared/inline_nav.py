# 把 piconav.html 统一替换进各组件（有标记的按标记，旧的按 <script>/*PicoNav… </script> 找）
import re, sys, os
here = os.path.dirname(os.path.abspath(__file__))
nav = open(os.path.join(here, 'piconav.html')).read().strip()
pat_new = re.compile(r'<!-- piconav:start.*?<!-- piconav:end -->', re.S)
pat_old = re.compile(r'<script>\n/\*\n  PicoNav：.*?</script>', re.S)
for p in sys.argv[1:]:
    s = open(p).read()
    if pat_new.search(s):
        s2, n = pat_new.subn(lambda m: nav, s)
    else:
        s2, n = pat_old.subn(lambda m: nav, s)
    assert n == 1, (p, n)
    open(p, 'w').write(s2)
    print('ok', os.path.basename(p))
