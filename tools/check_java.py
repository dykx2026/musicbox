# -*- coding: utf-8 -*-
"""
Java 静态审计：抓「javac 完全放行、真机必崩或必错」的 API 误用。

javac 只看类型，不看值的语义。很多坑类型对、值错，编译通过，装机一跑就崩：
  - setSelector(int) 要的是 drawable 资源 id，传 Color.TRANSPARENT(=0) 就去找 0 号资源
    → Resources$NotFoundException: Resource ID #0x0，启动即闪退
  - setTextColor(int) 要的是 ARGB 颜色值，传 R.color.xxx 会把资源 id 当颜色
  - setBackground(int) 在 API 21+ 要 Drawable，传颜色值不会报错但什么都不显示
  - setImageResource(0) 同 setSelector

用法：python check_java.py <工程根目录>
退出码 0 = 无问题，1 = 有问题
"""
import io
import os
import re
import sys

# 允许的「传进去是对象/资源引用」的写法
DRAWABLE_OK = re.compile(
    r'(new\s+\w*Drawable|ColorDrawable|StateListDrawable|GradientDrawable|'
    r'R\.(drawable|color|mipmap)\.|getDrawable|getResources\(\)\.getDrawable|'
    r'ContextCompat\.getDrawable|AppCompatResources|\.getConstantState)'
)

# 颜色常量：传进 drawable 位置就是错的
COLOR_CONST = re.compile(
    r'^(android\.graphics\.)?Color\.\w+$|'
    r'^0x[0-9a-fA-F]{1,8}$|'
    r'^0$|'
    r'^[A-Za-z_][\w.]*\.(BLACK|WHITE|RED|GREEN|BLUE|TRANSPARENT|GRAY|YELLOW|CYAN|MAGENTA)$'
)

# 单个文件里可以豁免的行（加上 // audit:ok 注释即可）
SKIP_MARK = 'audit:ok'


def split_args(s):
    """把 'a, b(c,d), e' 拆成 ['a','b(c,d)','e']"""
    out, depth, cur = [], 0, ''
    for ch in s:
        if ch in '([':
            depth += 1
        elif ch in ')]':
            depth -= 1
        if ch == ',' and depth == 0:
            out.append(cur.strip())
            cur = ''
        else:
            cur += ch
    if cur.strip():
        out.append(cur.strip())
    return out


def find_calls(text, name):
    """找出所有 name( ... ) 调用的参数串（处理嵌套括号）"""
    res = []
    pat = re.compile(re.escape(name) + r'\s*\(')
    for m in pat.finditer(text):
        i = m.end()
        depth = 1
        start = i
        while i < len(text) and depth > 0:
            if text[i] == '(':
                depth += 1
            elif text[i] == ')':
                depth -= 1
            i += 1
        if depth == 0:
            res.append((text[:start].count('\n') + 1, text[start:i - 1]))
    return res


def line_of(text, pos):
    return text[:pos].count('\n') + 1


problems = []


def add(path, lineno, msg):
    problems.append('%s:%d: %s' % (path, lineno, msg))


# ---- 规则表 -------------------------------------------------------------
# (方法名, 判据, 说明)
RULES = [
    ('setSelector', 'drawable',
     'setSelector 要 drawable 资源/f对象，传颜色值会崩 Resources$NotFoundException(0x0)，'
     '正确写法 setSelector(new ColorDrawable(color))'),
    ('setBackgroundResource', 'res',
     'setBackgroundResource 要资源 id，别传颜色值'),
]


def audit_file(path):
    with io.open(path, encoding='utf-8', errors='replace') as f:
        text = f.read()
    raw_lines = text.split('\n')

    # 规则 1/2：drawable / res 位置传了颜色
    for meth, kind, _msg in RULES:
        for lineno, args in find_calls(text, meth):
            a = split_args(args)
            if len(a) != 1:
                continue
            val = a[0]
            if SKIP_MARK in raw_lines[lineno - 1]:
                continue
            if kind == 'drawable':
                if DRAWABLE_OK.search(val):
                    continue
                if COLOR_CONST.match(val):
                    add(path, lineno, '%s(%s) —— %s' % (meth, val, _msg))
            else:
                if re.match(r'^R\.\w+\.\w+$', val):
                    continue
                if COLOR_CONST.match(val):
                    add(path, lineno, '%s(%s) 传的是颜色值不是资源 id' % (meth, val))

    # 规则 3：setTextColor / setBackgroundColor 传 R.xxx 资源 id（应为颜色值）
    for meth in ('setTextColor', 'setBackgroundColor'):
        for lineno, args in find_calls(text, meth):
            a = split_args(args)
            if not a:
                continue
            val = a[0] if len(a) == 1 else a[-1]
            if SKIP_MARK in raw_lines[lineno - 1]:
                continue
            if re.match(r'^R\.(color|drawable|mipmap)\.\w+$', val):
                add(path, lineno,
                    '%s(%s) 要 ARGB 颜色值，传资源 id 会显示成乱色；'
                    '想用资源请先 ContextCompat.getColor()' % (meth, val))

    # 规则 4：setImageResource / setBackgroundResource 传 0
    for meth in ('setImageResource', 'setBackgroundResource'):
        for lineno, args in find_calls(text, meth):
            a = split_args(args)
            if len(a) == 1 and a[0].strip() in ('0', 'null'):
                if SKIP_MARK in raw_lines[lineno - 1]:
                    continue
                add(path, lineno, '%s(%s) 会去找 0 号资源并崩溃' % (meth, a[0]))

    # 规则 5：new Handler() 在非 UI 类里（可能没 Looper）
    # 只警告没有 Looper.getMainLooper() 的构造
    for lineno, args in find_calls(text, 'new Handler'):
        if args.strip() == '':
            if SKIP_MARK in raw_lines[lineno - 1]:
                continue
            # 有 Looper.prepare 或在 Activity/View 子类里算正常，这里只提示
            pass

    # 规则 6：字符串字面量跨行（Java 不允许）
    # 必须真词法扫描：注释里的引号、字符字面量里的引号都不能算
    state = 'code'   # code / block / line / str / chr
    esc = False
    pos = 0
    lineno = 1
    while pos < len(text):
        ch = text[pos]
        nxt = text[pos + 1] if pos + 1 < len(text) else ''
        if state == 'code':
            if ch == '/' and nxt == '/':
                state = 'line'
                pos += 2
                continue
            if ch == '/' and nxt == '*':
                state = 'block'
                pos += 2
                continue
            if ch == '"':
                state = 'str'
            elif ch == "'":
                state = 'chr'
        elif state == 'line':
            if ch == '\n':
                state = 'code'
        elif state == 'block':
            if ch == '*' and nxt == '/':
                state = 'code'
                pos += 2
                lineno += 0
                continue
        elif state == 'str':
            if esc:
                esc = False
            elif ch == '\\':
                esc = True
            elif ch == '"':
                state = 'code'
            elif ch == '\n':
                add(path, lineno, '字符串字面量跨行（Java 不允许），检查引号配对')
                state = 'code'
        elif state == 'chr':
            if esc:
                esc = False
            elif ch == '\\':
                esc = True
            elif ch == "'":
                state = 'code'
        if ch == '\n':
            lineno += 1
        pos += 1


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else '.'
    java_root = os.path.join(root, 'app', 'java')
    if not os.path.isdir(java_root):
        print('AUDIT_ERROR: 找不到 %s' % java_root)
        return 2

    n = 0
    for dirpath, _, files in os.walk(java_root):
        for fn in files:
            if fn.endswith('.java'):
                audit_file(os.path.join(dirpath, fn))
                n += 1

    if problems:
        print('AUDIT_FAILED (%d 处):' % len(problems))
        for p in problems:
            print('  ' + p)
        return 1

    print('AUDIT_OK (%d 个 java 文件)' % n)
    return 0


if __name__ == '__main__':
    sys.exit(main())
