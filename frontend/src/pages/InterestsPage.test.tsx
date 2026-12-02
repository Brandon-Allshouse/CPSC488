// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fetchTopics } from '../api/feed';
import { ApiError } from '../api/client';
import { addTopic } from '../api/topics';
import InterestsPage, { subjectSections, topicsUnder } from './InterestsPage';

vi.mock('../api/feed', () => ({ fetchTopics: vi.fn() }));
vi.mock('../api/topics', () => ({ addTopic: vi.fn() }));

const topics = [
  { id: 1, name: 'Math', parentId: null },
  { id: 2, name: 'History', parentId: null },
  { id: 3, name: 'Biology', parentId: null },
  { id: 4, name: 'Algebra 2', parentId: 1 },
];

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(fetchTopics).mockResolvedValue(topics);
});

afterEach(() => {
  cleanup();
});

function topicBox() {
  return screen.getByRole('combobox', { name: 'Type a topic' });
}

function chip(name: string) {
  return screen.getByRole('button', { name });
}

describe('InterestsPage', () => {
  it('shows the brain logo in the top-left corner', () => {
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    expect(screen.getByRole('img', { name: 'BrainFeed brain logo' }).classList.contains('auth-logo')).toBe(true);
  });

  it('narrows the subjects down as you type in the topic box', async () => {
    const { container } = render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });

    fireEvent.change(topicBox(), { target: { value: 'ALGEBRA' } });
    // Math stays because Algebra 2 is part of it, and it opens so Algebra 2 can be seen
    const shown = [...container.querySelectorAll('details.subject')];
    expect(shown).toHaveLength(1);
    expect((shown[0] as HTMLDetailsElement).open).toBe(true);
    expect(screen.getByRole('button', { name: 'Algebra 2' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'All of History' })).toBeNull();
  });

  it('keeps picks made before searching', async () => {
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    fireEvent.click(await screen.findByRole('button', { name: 'All of History' }));
    fireEvent.change(topicBox(), { target: { value: 'math' } });
    fireEvent.change(topicBox(), { target: { value: '' } });
    expect(screen.getByRole('button', { name: 'All of History' }).getAttribute('aria-pressed')).toBe('true');
  });

  it('says when nothing matches the search', async () => {
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });
    fireEvent.change(topicBox(), { target: { value: 'underwater basket weaving' } });
    expect(screen.getByText(/We don't have “underwater basket weaving” yet\. Press Enter to add it\./)).toBeTruthy();
  });

  it('lists the topics from the backend', async () => {
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    expect(await screen.findByRole('button', { name: 'All of Math' })).toBeTruthy();
    expect(chip('All of History')).toBeTruthy();
    expect(chip('All of Biology')).toBeTruthy();
  });

  it('puts sub-subjects under their subject', async () => {
    const { container } = render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });

    // one section per subject, and Algebra 2 sits in the Math one
    const sections = container.querySelectorAll('details');
    expect(sections.length).toBe(3);
    const algebra = chip('Algebra 2');
    expect(algebra.closest('details')!.querySelector('summary')!.textContent).toBe('Math');
  });

  describe('typed topics filed under a sub-subject', () => {
    const deeper = [
      { id: 37, name: 'Cybersecurity', parentId: null },
      { id: 1000007, name: 'Security Certifications', parentId: 37 },
      { id: 125, name: 'CISSP', parentId: 1000007, ai: true },
      { id: 1000001, name: 'Network Security', parentId: 37 },
    ];

    it('shows them in their subject, right after their sub-subject and labeled with it', async () => {
      vi.mocked(fetchTopics).mockResolvedValue(deeper);
      render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
      const cissp = await screen.findByRole('button', { name: /CISSP/ });

      expect(cissp.textContent).toContain('Security Certifications ›');
      expect(cissp.closest('details')!.querySelector('summary')!.textContent).toBe('Cybersecurity');
      const order = [...cissp.parentElement!.querySelectorAll('button')].map((b) => b.textContent);
      expect(order.indexOf(cissp.textContent)).toBe(order.indexOf('Security Certifications') + 1);
    });

    it('can be found by searching, picked, counted and saved', async () => {
      vi.mocked(fetchTopics).mockResolvedValue(deeper);
      const onSave = vi.fn().mockResolvedValue(undefined);
      const { container } = render(<InterestsPage initial={[]} onSave={onSave} isGuest={false} />);
      await screen.findByRole('button', { name: /CISSP/ });

      fireEvent.change(topicBox(), { target: { value: 'ciss' } });
      const matches = screen.getAllByRole('button', { name: /CISSP/ });
      fireEvent.click(matches[matches.length - 1]);
      expect(container.querySelector('details summary')!.textContent).toBe('Cybersecurity · 1 picked');
      fireEvent.click(chip('Show my feed'));
      expect(onSave).toHaveBeenCalledWith([125]);
    });
  });

  it('can pick just a sub-subject and save it', async () => {
    const onSave = vi.fn().mockResolvedValue(undefined);
    render(<InterestsPage initial={[]} onSave={onSave} isGuest={false} />);
    await screen.findByRole('button', { name: 'Algebra 2' });

    fireEvent.click(chip('Algebra 2'));
    expect(chip('All of Math').getAttribute('aria-pressed')).toBe('false');
    fireEvent.click(chip('Show my feed'));

    expect(onSave).toHaveBeenCalledWith([4]);
  });

  it('shows how many are picked in each subject', async () => {
    const { container } = render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    await screen.findByRole('button', { name: 'Algebra 2' });

    fireEvent.click(chip('All of Math'));
    fireEvent.click(chip('Algebra 2'));
    expect(container.querySelector('details summary')!.textContent).toBe('Math · 2 picked');
  });

  it('opens the subjects that already have picks', async () => {
    const { container } = render(<InterestsPage initial={[4]} onSave={vi.fn()} isGuest={false} />);
    await screen.findByRole('button', { name: 'Algebra 2' });

    const [math, history] = container.querySelectorAll('details');
    expect(math.open).toBe(true);
    expect(history.open).toBe(false);
  });

  it('cannot save until a topic is picked', async () => {
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });
    expect((chip('Pick at least one topic') as HTMLButtonElement).disabled).toBe(true);

    fireEvent.click(chip('All of Math'));
    expect((chip('Show my feed') as HTMLButtonElement).disabled).toBe(false);
  });

  it('clicking a topic toggles it on and off', async () => {
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });

    fireEvent.click(chip('All of Math'));
    expect(chip('All of Math').getAttribute('aria-pressed')).toBe('true');
    fireEvent.click(chip('All of Math'));
    expect(chip('All of Math').getAttribute('aria-pressed')).toBe('false');
  });

  it('starts with the current interests picked', async () => {
    render(<InterestsPage initial={[2]} onSave={vi.fn()} isGuest={false} />);
    expect((await screen.findByRole('button', { name: 'All of History' })).getAttribute('aria-pressed')).toBe('true');
    expect(chip('All of Math').getAttribute('aria-pressed')).toBe('false');
  });

  it('saves the picked topics', async () => {
    const onSave = vi.fn().mockResolvedValue(undefined);
    render(<InterestsPage initial={[]} onSave={onSave} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });

    fireEvent.click(chip('All of Math'));
    fireEvent.click(chip('All of Biology'));
    fireEvent.click(chip('Show my feed'));

    expect(onSave).toHaveBeenCalledWith([1, 3]);
  });

  it('shows an error if saving fails', async () => {
    const onSave = vi.fn().mockRejectedValue(new Error('Not logged in.'));
    render(<InterestsPage initial={[1]} onSave={onSave} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });

    fireEvent.click(chip('Show my feed'));
    expect((await screen.findByRole('alert')).textContent).toBe('Not logged in.');
  });

  it('shows an error if the topics cannot be loaded', async () => {
    vi.mocked(fetchTopics).mockRejectedValue(new Error('down'));
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    expect((await screen.findByRole('alert')).textContent).toContain('Could not load topics');
  });

  it('loads the topics again from "Try again"', async () => {
    vi.mocked(fetchTopics).mockRejectedValueOnce(new Error('down'));
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('button', { name: 'All of Math' })).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('says to wait instead of refreshing when the topics are rate limited', async () => {
    vi.mocked(fetchTopics).mockRejectedValue(new ApiError(429, 'Too many requests. Wait a minute and try again.'));
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    expect((await screen.findByRole('alert')).textContent).toBe('Too many requests. Wait a minute and try again.');
  });

  it('only shows cancel when there is something to go back to', async () => {
    const onCancel = vi.fn();
    const { rerender } = render(<InterestsPage initial={[1]} onSave={vi.fn()} onCancel={onCancel} isGuest={false} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel' }));
    expect(onCancel).toHaveBeenCalled();

    rerender(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    expect(screen.queryByRole('button', { name: 'Cancel' })).toBeNull();
  });

  it('tells guests their picks are not saved', async () => {
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={true} />);
    expect(await screen.findByText(/as a guest they reset/)).toBeTruthy();
  });

  it('selects every subject at once', async () => {
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Select all subjects' }));

    expect(chip('All of Math').getAttribute('aria-pressed')).toBe('true');
    expect(chip('All of History').getAttribute('aria-pressed')).toBe('true');
    expect(chip('All of Biology').getAttribute('aria-pressed')).toBe('true');
    // sub-subjects are already included in their subject, so they aren't picked separately
    expect(chip('Algebra 2').getAttribute('aria-pressed')).toBe('false');
    expect(screen.getByRole('button', { name: 'Clear all' })).toBeTruthy();
  });

  it('saves exactly the subjects after selecting all', async () => {
    const onSave = vi.fn().mockResolvedValue(undefined);
    render(<InterestsPage initial={[4]} onSave={onSave} isGuest={false} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Select all subjects' }));
    fireEvent.click(screen.getByRole('button', { name: 'Show my feed' }));

    // Algebra 2 (4) is dropped because Math (1) covers it
    expect(onSave.mock.calls[0][0].sort()).toEqual([1, 2, 3]);
  });

  it('clears every pick once everything is selected', async () => {
    render(<InterestsPage initial={[1, 2, 3, 4]} onSave={vi.fn()} isGuest={false} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Clear all' }));

    for (const name of ['All of Math', 'All of History', 'All of Biology', 'Algebra 2']) {
      expect(chip(name).getAttribute('aria-pressed')).toBe('false');
    }
    expect(screen.getByRole('button', { name: 'Select all subjects' })).toBeTruthy();
    // nothing picked, so saving is blocked again
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Pick at least one topic' }).disabled).toBe(true);
  });

  it('goes back to "Select all" when one subject is unpicked', async () => {
    render(<InterestsPage initial={[1, 2, 3]} onSave={vi.fn()} isGuest={false} />);
    fireEvent.click(await screen.findByRole('button', { name: 'All of History' }));
    expect(screen.getByRole('button', { name: 'Select all subjects' })).toBeTruthy();
  });

  it('only shows Select all once the topics have loaded', async () => {
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    expect(screen.queryByRole('button', { name: 'Select all subjects' })).toBeNull();
    expect(await screen.findByRole('button', { name: 'Select all subjects' })).toBeTruthy();
    // the language dropdown that didn't translate anything is gone
    expect(screen.queryByRole('combobox', { name: 'Language' })).toBeNull();
  });

  it('guests get the topic box too, but are told new topics need a login', async () => {
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest />);
    await screen.findByRole('button', { name: 'All of Math' });
    expect(topicBox()).toBeTruthy();
    expect(screen.getByText(/Log in to add ones we don’t have yet/)).toBeTruthy();
  });

  it('typing a topic we have and pressing Enter picks it and opens its subject', async () => {
    const { container } = render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });
    fireEvent.change(topicBox(), { target: { value: 'algebra 2' } });
    fireEvent.submit(topicBox().closest('form')!);
    expect(chip('Algebra 2').getAttribute('aria-pressed')).toBe('true');
    expect((container.querySelector('details') as HTMLDetailsElement).open).toBe(true);
    expect(addTopic).not.toHaveBeenCalled();
  });

  it('a new topic shows up in its subject, picked, and gets saved', async () => {
    vi.mocked(addTopic).mockResolvedValue({
      topic: { id: 50, name: 'Matrices', parentId: 1, ai: true },
      created: true,
      similar: false,
    });
    const onSave = vi.fn().mockResolvedValue(undefined);
    render(<InterestsPage initial={[]} onSave={onSave} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });
    fireEvent.change(topicBox(), { target: { value: 'matrices' } });
    fireEvent.submit(topicBox().closest('form')!);

    // it's in the Math section, marked as added by a user, and already picked
    const added = await screen.findByRole('button', { name: 'Matrices, added by a user' });
    expect(added.getAttribute('aria-pressed')).toBe('true');
    expect(added.closest('details')!.querySelector('summary')!.textContent).toContain('Math');
    fireEvent.click(screen.getByRole('button', { name: 'Show my feed' }));
    expect(onSave).toHaveBeenCalledWith([50]);
  });

  it('a topic still waiting for its AI check says only they can see it', async () => {
    vi.mocked(addTopic).mockResolvedValue({
      topic: { id: 50, name: 'Matrices', parentId: 1, ai: true, waiting: true },
      created: true,
      similar: false,
    });
    render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });
    fireEvent.change(topicBox(), { target: { value: 'matrices' } });
    fireEvent.submit(topicBox().closest('form')!);
    // a text query: role queries over the whole picker are slow enough to time out here
    const note = await screen.findByText('only you until checked');
    expect(note.closest('button')!.textContent).toBe('Matrices, added by a user, only you until checked');
  });

  it('the list shows everything again after a topic is added', async () => {
    vi.mocked(addTopic).mockResolvedValue({
      topic: { id: 50, name: 'Matrices', parentId: 1, ai: true },
      created: true,
      similar: false,
    });
    const { container } = render(<InterestsPage initial={[]} onSave={vi.fn()} isGuest={false} />);
    await screen.findByRole('button', { name: 'All of Math' });
    fireEvent.change(topicBox(), { target: { value: 'matrices' } });
    fireEvent.submit(topicBox().closest('form')!);
    await screen.findByRole('button', { name: 'Matrices, added by a user' });
    expect(container.querySelectorAll('details.subject')).toHaveLength(3);
  });
});


describe('topicsUnder', () => {
  it('lists each sub-subject followed by the typed topics filed under it', () => {
    const list = [
      { id: 37, name: 'Cybersecurity', parentId: null },
      { id: 50, name: 'Network Security', parentId: 37 },
      { id: 51, name: 'Security Certifications', parentId: 37 },
      { id: 125, name: 'CISSP', parentId: 51 },
      { id: 126, name: 'OSCP', parentId: 51 },
      { id: 2, name: 'History', parentId: null },
    ];
    expect(topicsUnder(list, 37).map((t) => t.name)).toEqual(['Network Security', 'Security Certifications', 'CISSP', 'OSCP']);
    expect(topicsUnder(list, 2)).toEqual([]);
  });
});

describe('subjectSections', () => {
  it('gives every subject in order with the same topics topicsUnder finds for it', () => {
    const list = [
      { id: 51, name: 'Security Certifications', parentId: 37 },
      { id: 125, name: 'CISSP', parentId: 51 },
      { id: 37, name: 'Cybersecurity', parentId: null },
      { id: 2, name: 'History', parentId: null },
      { id: 50, name: 'Network Security', parentId: 37 },
    ];
    const sections = subjectSections(list);
    expect(sections.map((section) => section.subject.name)).toEqual(['Cybersecurity', 'History']);
    expect(sections[0].subs.map((t) => t.name)).toEqual(['Security Certifications', 'CISSP', 'Network Security']);
    expect(sections[0].subs).toEqual(topicsUnder(list, 37));
    expect(sections[1].subs).toEqual([]);
  });

  it('is empty when there are no topics yet', () => {
    expect(subjectSections([])).toEqual([]);
  });
});
