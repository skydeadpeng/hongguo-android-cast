// TV D-pad input focus-vs-edit separation.
//
// On Android TV WebView, focusing an editable <input> or <textarea> pops up
// the IME and swallows D-pad Up/Down/Left/Right keys, trapping remote users
// whenever they scroll past a search bar or form.
//
// Guarded text inputs stay readOnly while navigating so Up/Down/Left/Right
// glide over them cleanly. Pressing OK (Enter / click) explicitly enters edit
// mode and opens the soft keyboard; Back (Escape / __androidBack) or Up/Down
// on single-line inputs exits edit mode and restores seamless D-pad travel.

const NON_TEXT_TYPES = new Set([
  'checkbox', 'radio', 'button', 'submit', 'reset', 'file', 'hidden', 'range', 'color', 'image',
]);

export const TV_GRID_SELECTORS = [
  '.poster-grid',
  '.episode-grid',
  '.category-tabs',
  '.filter-chips',
  '.sort-toggle',
  '.section-tabs',
  '.iptv-grid',
  '.iptv-import-tabs',
  '.tvbox-grid',
  '.tvbox-chips',
  '.tvbox-filters',
  '.tvbox-episodes',
  '.tvbox-site-grid',
  '.tvbox-preset-grid',
  '.tvbox-search-form',
  '.search-controls',
  '.iptv-search-bar',
  '.iptv-pool-add',
  '.iptv-rename-row',
].join(',');

export function isTextInputControl(element) {
  if (!element || !element.tagName) return false;
  const tag = String(element.tagName).toUpperCase();
  if (tag === 'TEXTAREA') return true;
  if (tag !== 'INPUT') return false;
  const type = String(element.type || 'text').toLowerCase();
  return !NON_TEXT_TYPES.has(type);
}

export function isTvEditing(element) {
  return Boolean(element && element.getAttribute && element.getAttribute('data-tv-editing') === '1');
}

export function guardTextInput(element) {
  if (!isTextInputControl(element) || isTvEditing(element)) return false;
  if (element.getAttribute && element.getAttribute('data-tv-native-readonly') === '1') return false;
  if (!element.getAttribute?.('data-tv-guard') && element.readOnly) {
    element.setAttribute?.('data-tv-native-readonly', '1');
    return false;
  }
  element.readOnly = true;
  element.setAttribute?.('data-tv-guard', '1');
  return true;
}

export function guardAllTextInputs(root) {
  if (!root || !root.querySelectorAll) return;
  const nodes = root.querySelectorAll('input,textarea');
  for (let i = 0; i < nodes.length; i++) guardTextInput(nodes[i]);
}

export function enterTvEditMode(element, onKeyboard) {
  if (!isTextInputControl(element)) return false;
  if (element.disabled || element.getAttribute?.('data-tv-native-readonly') === '1') return false;
  element.readOnly = false;
  element.setAttribute?.('data-tv-editing', '1');
  element.focus?.();
  try {
    const len = typeof element.value === 'string' ? element.value.length : 0;
    if (typeof element.setSelectionRange === 'function') {
      element.setSelectionRange(len, len);
    }
  } catch { /* number/email/search inputs on older WebViews may reject setSelectionRange */ }
  onKeyboard?.('show');
  return true;
}

export function exitTvEditMode(element, onKeyboard) {
  if (!element || !isTextInputControl(element)) return false;
  const wasEditing = isTvEditing(element);
  element.readOnly = true;
  element.removeAttribute?.('data-tv-editing');
  element.setAttribute?.('data-tv-guard', '1');
  if (wasEditing) onKeyboard?.('hide');
  return wasEditing;
}

/**
 * Pure key decision for a focused text input on TV.
 *
 * Returns one of:
 * - 'enter_edit'      : Enter/OK on a guarded (non-editing) input -> enter edit mode
 * - 'navigate'        : D-pad navigation away from input (exiting edit mode if needed)
 * - 'exit_edit'       : Escape/Back while editing -> leave edit mode, keep focus
 * - 'submit_and_exit' : Enter on an editing single-line input -> exit edit & submit form
 * - 'passthrough'     : Let the input handle text cursor / newline / typing normally
 */
export function decideTvInputKeyAction({
  tagName,
  type = 'text',
  key,
  isEditing = false,
  selectionStart = 0,
  selectionEnd = 0,
  valueLength = 0,
}) {
  const tag = String(tagName || '').toUpperCase();
  const isTextarea = tag === 'TEXTAREA';
  const isText = isTextarea || (tag === 'INPUT' && !NON_TEXT_TYPES.has(String(type || 'text').toLowerCase()));
  if (!isText) return 'passthrough';

  const isArrow = key === 'ArrowUp' || key === 'ArrowDown' || key === 'ArrowLeft' || key === 'ArrowRight';
  if (!isEditing) {
    if (key === 'Enter' || key === ' ') return 'enter_edit';
    if (isArrow) return 'navigate';
    return 'passthrough';
  }

  // Explicitly editing
  if (key === 'Escape') return 'exit_edit';
  if (!isTextarea) {
    if (key === 'ArrowUp' || key === 'ArrowDown') return 'navigate';
    if (key === 'Enter') return 'submit_and_exit';
    return 'passthrough';
  }

  // Multi-line textarea editing: allow internal navigation, escape cleanly at top/bottom edge
  if (key === 'ArrowUp' && selectionStart === 0 && selectionEnd === 0) return 'navigate';
  if (key === 'ArrowDown' && selectionStart >= valueLength && selectionEnd >= valueLength) return 'navigate';
  return 'passthrough';
}
