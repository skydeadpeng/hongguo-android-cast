import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Check, ChevronDown, X } from '../components/icons.jsx';

/**
 * Adaptive selector:
 * - Phone / Desktop: renders a native <select> unchanged.
 * - Android TV WebView: renders a D-pad focusable trigger button that opens a
 *   centered, focus-trapped dark overlay (grid for large lists like 31 IPTV
 *   provinces, spacious list for short lists), completely bypassing broken
 *   Android TV WebView native <select> popups.
 */
export default function TvSelect({
  isTv = false,
  id,
  ariaLabel,
  title,
  value,
  options = [],
  disabled = false,
  className = '',
  columns = 'auto',
  onChange,
}) {
  const [open, setOpen] = useState(false);
  const triggerRef = useRef(null);
  const activeOptionRef = useRef(null);
  const firstOptionRef = useRef(null);
  const closeBtnRef = useRef(null);

  const selectedValue = String(value ?? '');
  const selectedOption = useMemo(
    () => options.find(opt => String(opt.value ?? '') === selectedValue) || options[0] || null,
    [options, selectedValue]
  );

  const closeAndRestoreFocus = useCallback(() => {
    setOpen(false);
    requestAnimationFrame(() => {
      if (triggerRef.current?.isConnected) {
        triggerRef.current.focus();
      }
    });
  }, []);

  useEffect(() => {
    if (disabled && open) setOpen(false);
  }, [disabled, open]);

  useEffect(() => {
    if (!open || !isTv) return undefined;
    const focusTimer = requestAnimationFrame(() => {
      const target = activeOptionRef.current || firstOptionRef.current || closeBtnRef.current;
      if (target?.isConnected) {
        target.focus();
        target.scrollIntoView?.({ block: 'nearest', inline: 'nearest' });
      }
    });
    const onDialogBack = (event) => {
      event.preventDefault();
      closeAndRestoreFocus();
    };
    const onKeyDown = (event) => {
      if (event.key === 'Escape' || event.key === 'GoBack' || event.key === 'BrowserBack') {
        event.preventDefault();
        event.stopPropagation();
        closeAndRestoreFocus();
      }
    };
    window.addEventListener('tvdialogback', onDialogBack);
    document.addEventListener('keydown', onKeyDown, true);
    return () => {
      cancelAnimationFrame(focusTimer);
      window.removeEventListener('tvdialogback', onDialogBack);
      document.removeEventListener('keydown', onKeyDown, true);
    };
  }, [open, isTv, closeAndRestoreFocus]);

  if (!isTv) {
    return (
      <select
        id={id}
        aria-label={ariaLabel}
        className={className || undefined}
        value={value}
        disabled={disabled}
        onChange={event => onChange?.(event.target.value)}
      >
        {options.map(opt => (
          <option key={String(opt.value ?? '')} value={opt.value}>
            {opt.optionLabel ?? opt.label}
          </option>
        ))}
      </select>
    );
  }

  const pinnedOptions = options.filter(opt => opt.pinned);
  const mainOptions = options.filter(opt => !opt.pinned);
  const useGrid = columns === 'grid' || (columns === 'auto' && mainOptions.length > 6);
  const dialogTitle = title || ariaLabel || '请选择';
  const triggerText = selectedOption
    ? (selectedOption.triggerLabel ?? selectedOption.optionLabel ?? selectedOption.label)
    : dialogTitle;

  const choose = (optValue) => {
    setOpen(false);
    onChange?.(optValue);
    requestAnimationFrame(() => {
      if (triggerRef.current?.isConnected) {
        triggerRef.current.focus();
      }
    });
  };

  let assignedFirst = false;
  const renderOptionButton = (opt, extraClass = '') => {
    const optVal = String(opt.value ?? '');
    const selected = optVal === selectedValue;
    const isFirst = !assignedFirst;
    assignedFirst = true;
    return (
      <button
        key={optVal}
        ref={node => {
          if (selected) activeOptionRef.current = node;
          if (isFirst) firstOptionRef.current = node;
        }}
        type="button"
        role="option"
        aria-selected={selected}
        className={`tv-select-option${selected ? ' selected' : ''}${opt.muted ? ' muted' : ''}${extraClass ? ` ${extraClass}` : ''}`}
        onClick={() => choose(opt.value)}
      >
        <span className="tv-select-option-main">
          <span className="tv-select-option-label">{opt.label}</span>
          {opt.note && <span className="tv-select-option-note">{opt.note}</span>}
        </span>
        {selected && <Check size={17} className="tv-select-check" />}
      </button>
    );
  };

  activeOptionRef.current = null;
  firstOptionRef.current = null;

  return (
    <>
      <button
        ref={triggerRef}
        type="button"
        id={id}
        className={`tv-select-trigger${className ? ` ${className}` : ''}`}
        aria-label={ariaLabel}
        aria-haspopup="listbox"
        aria-expanded={open}
        disabled={disabled}
        onClick={() => { if (!disabled) setOpen(true); }}
      >
        <span className="tv-select-value">{triggerText}</span>
        <ChevronDown size={18} className="tv-select-caret" />
      </button>
      {open && typeof document !== 'undefined' && createPortal(
        <div
          className="tv-select-backdrop"
          role="dialog"
          aria-modal="true"
          aria-label={dialogTitle}
          onClick={event => {
            event.stopPropagation();
            if (event.target === event.currentTarget) closeAndRestoreFocus();
          }}
        >
          <div className={`tv-select-dialog${useGrid ? ' wide' : ''}`}>
            <header className="tv-select-head">
              <h2>{dialogTitle}</h2>
              <button
                ref={closeBtnRef}
                type="button"
                className="tv-select-close"
                aria-label="关闭"
                onClick={closeAndRestoreFocus}
              >
                <X size={18} />关闭
              </button>
            </header>
            <div className="tv-select-body" role="listbox" aria-label={dialogTitle}>
              {pinnedOptions.length > 0 && (
                <div className="tv-select-pinned">
                  {pinnedOptions.map(opt => renderOptionButton(opt, 'pinned'))}
                </div>
              )}
              <div className={useGrid ? 'tv-select-grid' : 'tv-select-list'}>
                {mainOptions.map(opt => renderOptionButton(opt))}
              </div>
            </div>
            <p className="tv-select-hint">方向键选择 · 确认键选定 · 返回键取消</p>
          </div>
        </div>,
        document.body
      )}
    </>
  );
}
