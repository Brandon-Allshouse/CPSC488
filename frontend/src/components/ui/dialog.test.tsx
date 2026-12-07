// @vitest-environment jsdom
import { useState } from 'react';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { Dialog } from './dialog';
import ShortcutsDialog from '../ShortcutsDialog';

afterEach(cleanup);

// A page with a button that opens a dialog holding two more buttons.
function Page({ onClose }: { onClose?: () => void }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button type="button" onClick={() => setOpen(true)}>Open</button>
      <Dialog open={open} onClose={() => { onClose?.(); setOpen(false); }} title="Test dialog" description="Plain words.">
        <button type="button">First</button>
        <button type="button">Last</button>
      </Dialog>
    </>
  );
}

function open() {
  const opener = screen.getByRole('button', { name: 'Open' });
  opener.focus();
  fireEvent.click(opener);
  return opener;
}

it('is a labelled modal that takes focus when it opens', () => {
  render(<Page />);
  expect(screen.queryByRole('dialog')).toBeNull();
  open();
  const dialog = screen.getByRole('dialog', { name: 'Test dialog' });
  expect(dialog.getAttribute('aria-modal')).toBe('true');
  expect(dialog.getAttribute('aria-describedby')).toBeTruthy();
  expect(document.getElementById(dialog.getAttribute('aria-describedby')!)!.textContent).toBe('Plain words.');
  // the close button is the first thing in it
  expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Close' }));
});

it('keeps Tab and Shift+Tab inside it', () => {
  render(<Page />);
  open();
  const close = screen.getByRole('button', { name: 'Close' });
  const last = screen.getByRole('button', { name: 'Last' });
  last.focus();
  fireEvent.keyDown(last, { key: 'Tab' });
  expect(document.activeElement).toBe(close);
  fireEvent.keyDown(close, { key: 'Tab', shiftKey: true });
  expect(document.activeElement).toBe(last);
  // focus that somehow got outside is pulled back in
  screen.getByRole('button', { name: 'Open' }).focus();
  fireEvent.keyDown(document.body, { key: 'Tab' });
  expect(document.activeElement).toBe(close);
});

it('closes with Escape and gives focus back to what opened it', () => {
  const onClose = vi.fn();
  render(<Page onClose={onClose} />);
  const opener = open();
  fireEvent.keyDown(document.activeElement!, { key: 'Escape' });
  expect(onClose).toHaveBeenCalledOnce();
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(document.activeElement).toBe(opener);
});

it('closes on a click on the dimmed page but not inside it', () => {
  render(<Page />);
  open();
  fireEvent.mouseDown(screen.getByRole('button', { name: 'First' }));
  expect(screen.getByRole('dialog')).toBeTruthy();
  fireEvent.mouseDown(document.querySelector('[data-slot="dialog-overlay"]')!);
  expect(screen.queryByRole('dialog')).toBeNull();
});

it('lists every feed shortcut', () => {
  render(<ShortcutsDialog open onClose={() => {}} />);
  const dialog = screen.getByRole('dialog', { name: 'Keyboard shortcuts' });
  const keys = [...dialog.querySelectorAll('kbd')].map((key) => key.textContent);
  expect(keys).toEqual(['↓', 'J', '↑', 'K', 'L', 'D', 'S', 'Q', '?', 'Esc']);
  expect(dialog.textContent).toContain('Like the video');
  expect(dialog.textContent).toContain('Saving needs an account');
});
