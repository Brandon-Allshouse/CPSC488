// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { questionType } from '@/lib/questionTypes';
import { AnswerOptions, QuestionText } from './QuizQuestion';

afterEach(cleanup);

describe('questionType', () => {
  it('reads the type, and treats missing or unknown as multiple choice', () => {
    expect(questionType({ type: 'true_false' })).toBe('true_false');
    expect(questionType({ type: 'fill_blank' })).toBe('fill_blank');
    expect(questionType({})).toBe('multiple_choice');
    expect(questionType({ type: 'essay' })).toBe('multiple_choice');
  });
});

describe('QuestionText', () => {
  it('shows multiple choice and true/false text as it is, underscores and all', () => {
    const { container } = render(<QuestionText type="multiple_choice" question="What is snake_case or ____?" />);
    expect(container.textContent).toBe('What is snake_case or ____?');
    expect(container.querySelector('.quiz-blank')).toBeNull();
  });

  it('shows a fill-in-the-blank sentence with a blank, then the right word in it', () => {
    const { container, rerender } = render(<QuestionText type="fill_blank" question="Cells ____ to grow." />);
    expect(container.textContent).toContain('Cells');
    expect(container.querySelector('.quiz-blank')?.textContent).toContain('blank');
    rerender(<QuestionText type="fill_blank" question="Cells ____ to grow." chosen="divide" answer="divide" />);
    expect(container.querySelector('.quiz-blank')?.textContent).toBe('divide');
    expect(container.querySelector('.quiz-blank s')).toBeNull();
  });

  it('crosses out a wrong word and shows the right one', () => {
    const { container } = render(<QuestionText type="fill_blank" question="Cells ____ to grow." chosen="sing" answer="divide" />);
    const blank = container.querySelector('.quiz-blank');
    expect(blank?.querySelector('s')?.textContent).toBe('sing');
    expect(blank?.textContent).toContain('You picked sing; the answer is');
    expect(blank?.textContent?.endsWith('divide')).toBe(true);
  });

  it('renders model text as text, never HTML', () => {
    const sneaky = '<img src=x onerror="alert(1)"> ____';
    const { container } = render(<QuestionText type="fill_blank" question={sneaky} chosen="<b>x</b>" answer="<b>x</b>" />);
    expect(container.querySelector('img')).toBeNull();
    expect(container.querySelector('b')).toBeNull();
  });
});

describe('AnswerOptions', () => {
  it('gives each kind its own labelled group', () => {
    const onPick = vi.fn();
    render(<AnswerOptions type="true_false" options={['True', 'False']} disabled={false} onPick={onPick} optionClass="x" />);
    const group = screen.getByRole('group', { name: 'True or false' });
    expect(group.className).toContain('grid-cols-2');
    fireEvent.click(screen.getByRole('button', { name: 'False' }));
    expect(onPick).toHaveBeenCalledWith(1);
    cleanup();
    render(<AnswerOptions type="fill_blank" options={['a', 'b', 'c', 'd']} disabled={false} onPick={onPick} optionClass="x" />);
    expect(screen.getByRole('group', { name: 'Word bank' }).querySelectorAll('button.rounded-full')).toHaveLength(4);
    cleanup();
    render(<AnswerOptions type="multiple_choice" options={['a', 'b', 'c', 'd']} disabled={false} onPick={onPick} optionClass="x" />);
    expect(screen.getByRole('group', { name: 'Options' })).toBeTruthy();
  });

  it('marks the pick and the right answer, and turns off when asked', () => {
    render(
      <AnswerOptions type="true_false" options={['True', 'False']} choice={0} answerIndex={1} disabled onPick={vi.fn()}
        optionClass="x" choiceLabel="Your retry" extra={(i) => i === 0 && <span>first</span>} />,
    );
    expect(screen.getByLabelText('Correct answer').closest('button')?.textContent).toBe('False');
    expect(screen.getByLabelText('Your retry').closest('button')?.textContent).toBe('Truefirst');
    expect(screen.getByRole('button', { name: /True/ }).getAttribute('aria-pressed')).toBe('true');
    expect((screen.getByRole('button', { name: /False/ }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('shows a spinner on the pick while it is checked', () => {
    render(<AnswerOptions type="fill_blank" options={['a', 'b', 'c', 'd']} choice={2} checking disabled onPick={vi.fn()} optionClass="x" />);
    expect(screen.getByLabelText('Checking').closest('button')?.textContent).toBe('c');
  });
});
