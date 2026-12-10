// Progressive enhancements; the app works without JavaScript (the editor is then a plain textarea).

// Press "/" to focus the search box.
document.addEventListener('keydown', function (e) {
    var tag = document.activeElement ? document.activeElement.tagName : '';
    if (e.key === '/' && tag !== 'INPUT' && tag !== 'TEXTAREA' && tag !== 'SELECT') {
        var q = document.getElementById('q');
        if (q) {
            e.preventDefault();
            q.focus();
            q.select();
        }
    }
});

// ---------------------------------------------------------------- description editor
(function () {
    var editor = document.querySelector('.editor');
    if (!editor) {
        return;
    }
    var ta = editor.querySelector('textarea');
    var preview = editor.querySelector('.preview');
    var toolbar = editor.querySelector('.toolbar');
    var previewBtn = toolbar.querySelector('[data-cmd="preview"]');

    function changed() {
        ta.dispatchEvent(new Event('input', {bubbles: true}));
    }

    // Wrap the selection with a marker pair (or insert the pair with a placeholder).
    function wrap(before, after, placeholder) {
        var s = ta.selectionStart, e = ta.selectionEnd;
        var sel = ta.value.substring(s, e);
        var text = sel || placeholder;
        ta.setRangeText(before + text + after, s, e, 'end');
        ta.setSelectionRange(s + before.length, s + before.length + text.length);
        changed();
    }

    // Prefix every selected line (toggle off when all lines already carry the prefix).
    function prefixLines(prefixFn, matchRe) {
        var v = ta.value;
        var s = v.lastIndexOf('\n', ta.selectionStart - 1) + 1;
        var eIdx = v.indexOf('\n', ta.selectionEnd);
        var e = eIdx === -1 ? v.length : eIdx;
        var lines = v.substring(s, e).split('\n');
        var allPrefixed = lines.every(function (l) { return matchRe.test(l); });
        var out = lines.map(function (l, i) {
            return allPrefixed ? l.replace(matchRe, '') : prefixFn(i) + l;
        });
        ta.setRangeText(out.join('\n'), s, e, 'select');
        changed();
    }

    function codeBlock() {
        var s = ta.selectionStart, e = ta.selectionEnd;
        var sel = ta.value.substring(s, e) || 'code';
        var lead = (s > 0 && ta.value.charAt(s - 1) !== '\n') ? '\n' : '';
        var block = lead + '```\n' + sel + '\n```\n';
        ta.setRangeText(block, s, e, 'end');
        changed();
    }

    function link() {
        var s = ta.selectionStart, e = ta.selectionEnd;
        var label = ta.value.substring(s, e) || 'link text';
        var url = window.prompt('Link address (https://...)', 'https://');
        if (!url || !/^https?:\/\/\S+$/.test(url)) {
            return;
        }
        ta.setRangeText('[' + label + '](' + url + ')', s, e, 'end');
        changed();
    }

    function togglePreview() {
        if (!preview.hidden) {
            preview.hidden = true;
            ta.hidden = false;
            previewBtn.classList.remove('active');
            setToolsDisabled(false);
            ta.focus();
            return;
        }
        var body = new URLSearchParams();
        body.set('text', ta.value);
        fetch(editor.getAttribute('data-preview-url'), {method: 'POST', body: body})
            .then(function (r) { return r.text(); })
            .then(function (html) {
                preview.innerHTML = html || '<p class="muted">Nothing to preview.</p>';
                preview.hidden = false;
                ta.hidden = true;
                previewBtn.classList.add('active');
                setToolsDisabled(true);
            })
            .catch(function () {
                preview.textContent = 'Preview is not available.';
                preview.hidden = false;
            });
    }

    function setToolsDisabled(disabled) {
        toolbar.querySelectorAll('button').forEach(function (b) {
            if (b !== previewBtn) {
                b.disabled = disabled;
            }
        });
    }

    var commands = {
        bold: function () { wrap('**', '**', 'bold text'); },
        italic: function () { wrap('*', '*', 'italic text'); },
        underline: function () { wrap('++', '++', 'underlined text'); },
        strike: function () { wrap('~~', '~~', 'struck text'); },
        codeblock: codeBlock,
        link: link,
        h1: function () { prefixLines(function () { return '# '; }, /^#\s+/); },
        h2: function () { prefixLines(function () { return '## '; }, /^##\s+/); },
        preview: togglePreview
    };

    toolbar.addEventListener('click', function (ev) {
        var btn = ev.target.closest('button[data-cmd]');
        if (!btn || btn.disabled) {
            return;
        }
        ev.preventDefault();
        commands[btn.getAttribute('data-cmd')]();
        if (btn !== previewBtn) {
            ta.focus();
        }
    });

    ta.addEventListener('keydown', function (ev) {
        if (!(ev.ctrlKey || ev.metaKey) || ev.altKey) {
            return;
        }
        var key = ev.key.toLowerCase();
        var map = {b: 'bold', i: 'italic', u: 'underline'};
        if (map[key]) {
            ev.preventDefault();
            commands[map[key]]();
        }
    });
})();
