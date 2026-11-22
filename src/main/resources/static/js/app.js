/*
 * Marks the document as scripted. The neon reveal hides blocks with CSS, and that rule only applies
 * under .js-reveal, so a page whose script never runs still shows everything.
 */
document.documentElement.classList.add('js-reveal');

/*
 * Thin vanilla helpers. The interactive behaviour of the UI is four things: adding and removing the editor
 * rows of a rule or a report, a master checkbox on the message table, a one-shot entrance for the blocks and
 * the self-dismissing confirmation notice. Everything else is a plain form post.
 */
document.addEventListener('DOMContentLoaded', function () {
    revealBlocks();
    conditionRows();
    columnRows();
    selectAllBoxes();
    autoDismissNotices();
});

function prefersReducedMotion() {
    return window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

/*
 * The entrance is one-shot: every block rises once, a few dozen milliseconds after the page is ready,
 * and nothing moves again while the user scrolls. Revealing on every scroll made the whole screen look
 * like it was flickering. Without JavaScript the blocks are simply visible - see the .js-reveal guard.
 */
function revealBlocks() {
    var blocks = document.querySelectorAll('.reveal');
    if (prefersReducedMotion()) {
        document.documentElement.classList.remove('js-reveal');
        return;
    }
    blocks.forEach(function (block, index) {
        block.style.animationDelay = Math.min(index * 60, 300) + 'ms';
        block.classList.add('shown');
    });
}

function conditionRows() {
    editorRows('[data-condition-rows]', 'condition-row-template', '[data-add-condition]',
        '[data-remove-condition]', 'conditions');
}

/*
 * The columns of a report are edited the same way its conditions are: a new row is given the next free
 * index, because Spring binds a list by the position written into its name.
 */
function columnRows() {
    editorRows('[data-column-rows]', 'column-row-template', '[data-add-column]',
        '[data-remove-column]', 'fields');
}

/*
 * One behaviour, two editors. Names carry the index of the row they belong to, so a removed row is not
 * renumbered: the binder simply skips the hole, and the lists of the form stay in the order they were sent.
 */
function editorRows(containerSelector, templateId, addButtonSelector, removeSelector, namePrefix) {
    var rows = document.querySelector(containerSelector);
    var template = document.getElementById(templateId);
    var addButton = document.querySelector(addButtonSelector);
    if (!rows || !template || !addButton) {
        return;
    }

    function nextIndex() {
        var max = -1;
        rows.querySelectorAll('[name^="' + namePrefix + '["]').forEach(function (element) {
            var match = element.name.match(new RegExp('^' + namePrefix + '\\[(\\d+)]'));
            if (match) {
                max = Math.max(max, Number(match[1]));
            }
        });
        return max + 1;
    }

    addButton.addEventListener('click', function () {
        var html = template.innerHTML.split('__INDEX__').join(String(nextIndex()));
        rows.insertAdjacentHTML('beforeend', html);
    });

    rows.addEventListener('click', function (event) {
        var button = event.target.closest(removeSelector);
        if (!button) {
            return;
        }
        if (rows.querySelectorAll('tr').length <= 1) {
            return;
        }
        button.closest('tr').remove();
    });
}

/*
 * "Select all" checkbox of the message table. Kept separate from the block above so that the two
 * behaviours stay independent.
 */
function selectAllBoxes() {
    var master = document.querySelector('[data-select-all]');
    if (!master) {
        return;
    }
    var form = master.closest('form');
    if (!form) {
        return;
    }
    var boxes = form.querySelectorAll('input[name="ids"]');

    master.addEventListener('change', function () {
        boxes.forEach(function (box) {
            box.checked = master.checked;
        });
    });

    boxes.forEach(function (box) {
        box.addEventListener('change', function () {
            var selected = 0;
            boxes.forEach(function (other) {
                if (other.checked) {
                    selected++;
                }
            });
            master.checked = selected === boxes.length;
            master.indeterminate = selected > 0 && selected < boxes.length;
        });
    });
}

/*
 * Confirmation notices fade away on their own, error notices stay until they are dismissed.
 */
function autoDismissNotices() {
    if (typeof bootstrap === 'undefined' || !bootstrap.Alert) {
        return;
    }
    document.querySelectorAll('[data-auto-dismiss]').forEach(function (notice) {
        window.setTimeout(function () {
            bootstrap.Alert.getOrCreateInstance(notice).close();
        }, 6000);
    });
}
