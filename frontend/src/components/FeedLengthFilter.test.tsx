// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import FeedLengthFilter from './FeedLengthFilter';

afterEach(cleanup);

describe('FeedLengthFilter', () => {
  it('is one labelled group of three radio buttons with the current choice checked', () => {
    render(<FeedLengthFilter value="short" onChange={vi.fn()} />);
    const group = screen.getByRole('group', { name: 'Video length' });
    const radios = within(group).getAllByRole<HTMLInputElement>('radio');
    expect(radios.map((radio) => radio.value)).toEqual(['any', 'short', 'long']);
    expect(radios.map((radio) => radio.checked)).toEqual([false, true, false]);
    // the visible labels are short; screen readers also hear what each one means
    expect(within(group).getByRole('radio', { name: 'Shorts. Videos up to a minute long' })).toBe(radios[1]);
    expect(within(group).getByRole('radio', { name: 'Long. Videos over a minute long' })).toBe(radios[2]);
  });

  it('says which length was picked', () => {
    const onChange = vi.fn();
    render(<FeedLengthFilter value="any" onChange={onChange} />);
    fireEvent.click(screen.getByRole('radio', { name: /^Long/ }));
    expect(onChange).toHaveBeenCalledWith('long');
    fireEvent.click(screen.getByText('Shorts'));
    expect(onChange).toHaveBeenLastCalledWith('short');
  });
});
