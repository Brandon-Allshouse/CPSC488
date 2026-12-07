import type { ReactNode } from 'react';
import { CheckCircle2, Loader2, XCircle } from 'lucide-react';
import { BLANK, type QuestionType } from '@/lib/questionTypes';
import { cn } from '@/lib/utils';

// The question text and answer buttons shared by every place a quiz question is answered: the
// quiz under a video (StudyBox), checkpoints, Review cards and the Review tab. Everything here
// was written by the LLM, so it's rendered as plain JSX text only.

interface QuestionTextProps {
  type: QuestionType;
  question: string;
  /** The option picked, once one is (fills the blank of a fill-in-the-blank question). */
  chosen?: string;
  /** The right option, once the backend has said which it is. */
  answer?: string;
  className?: string;
}

/**
 * The question. A fill-in-the-blank sentence shows its blank as a line that fills with the
 * chosen word after answering: green when right, or crossed out in red with the right word
 * beside it. The other kinds are their text as it is.
 */
export function QuestionText({ type, question, chosen, answer, className }: QuestionTextProps) {
  const at = type === 'fill_blank' ? question.indexOf(BLANK) : -1;
  if (at < 0) return <span className={className}>{question}</span>;
  const before = question.slice(0, at);
  const after = question.slice(at + BLANK.length);
  const right = answer !== undefined && chosen === answer;
  return (
    <span className={className}>
      {before}
      <span
        className={cn(
          'quiz-blank mx-0.5 inline-block min-w-16 border-b-2 border-primary px-1 text-center',
          answer !== undefined && (right ? 'border-success text-success' : 'border-destructive'),
        )}
      >
        {chosen === undefined ? (
          <>
            <span className="sr-only">blank</span>
            <span aria-hidden="true">&nbsp;</span>
          </>
        ) : answer === undefined || right ? (
          <span className="font-semibold">{chosen}</span>
        ) : (
          <>
            <span className="sr-only">{`You picked ${chosen}; the answer is `}</span>
            <s aria-hidden="true" className="font-semibold text-destructive">{chosen}</s>{' '}
            <span className="font-semibold text-success">{answer}</span>
          </>
        )}
      </span>
      {after}
    </span>
  );
}

interface AnswerOptionsProps {
  type: QuestionType;
  options: string[];
  /** The option picked (also while it's being checked). */
  choice?: number;
  /** The right option, once the backend has said. */
  answerIndex?: number;
  /** True while the pick is being checked: a spinner shows on it. */
  checking?: boolean;
  disabled: boolean;
  onPick: (index: number) => void;
  /** A class on every button, e.g. "study-option", so each place can be styled and found in tests. */
  optionClass: string;
  /** What the cross on a wrong pick is called for screen readers. */
  choiceLabel?: string;
  /** Something extra after an option's text, like the "Your first answer" badge. */
  extra?: (index: number) => ReactNode;
  /** Columns for multiple choice; true/false is always two side by side. */
  gridClass?: string;
}

const GROUP_LABELS: Record<QuestionType, string> = {
  multiple_choice: 'Options',
  true_false: 'True or false',
  fill_blank: 'Word bank',
};

/**
 * The answer buttons: multiple choice as a grid, true/false as two big buttons, and a
 * fill-in-the-blank word bank as a row of chips. Real buttons with aria-pressed, so Tab, Enter
 * and Space work and screen readers hear which one was picked; after answering, the right one
 * gets a tick and a wrong pick a cross, each with a label.
 */
export function AnswerOptions({
  type,
  options,
  choice,
  answerIndex,
  checking = false,
  disabled,
  onPick,
  optionClass,
  choiceLabel = 'Your answer',
  extra,
  gridClass = 'grid gap-2 sm:grid-cols-2',
}: AnswerOptionsProps) {
  const answered = answerIndex !== undefined;
  return (
    <div
      role="group"
      aria-label={GROUP_LABELS[type]}
      className={cn(
        type === 'true_false' && 'grid grid-cols-2 gap-2',
        type === 'fill_blank' && 'flex flex-wrap gap-2',
        type === 'multiple_choice' && gridClass,
      )}
    >
      {options.map((option, index) => {
        const isAnswer = answered && index === answerIndex;
        const isChoice = index === choice;
        return (
          <button
            key={index}
            type="button"
            className={cn(
              optionClass,
              'flex cursor-pointer items-start gap-2 border text-left text-sm transition-colors duration-150 hover:bg-accent disabled:cursor-default',
              type === 'multiple_choice' && 'flex-wrap rounded-md px-3 py-2',
              type === 'true_false' && 'items-center justify-center rounded-lg px-3 py-4 text-base font-semibold',
              type === 'fill_blank' && 'items-center rounded-full px-3 py-1.5 font-medium',
              isAnswer && 'border-success bg-success-soft hover:bg-success-soft',
              answered && isChoice && !isAnswer && 'border-destructive bg-destructive-soft hover:bg-destructive-soft',
              answered && !isAnswer && !isChoice && 'text-muted-foreground hover:bg-transparent',
            )}
            aria-pressed={isChoice}
            disabled={disabled}
            onClick={() => onPick(index)}
          >
            {checking && isChoice && <Loader2 aria-label="Checking" className="mt-0.5 size-4 shrink-0 animate-spin" />}
            {isAnswer && <CheckCircle2 aria-label="Correct answer" className="mt-0.5 size-4 shrink-0 text-success" />}
            {answered && isChoice && !isAnswer && (
              <XCircle aria-label={choiceLabel} className="mt-0.5 size-4 shrink-0 text-destructive" />
            )}
            <span className={cn('break-words', type === 'multiple_choice' && 'min-w-[7rem] flex-1')}>{option}</span>
            {extra?.(index)}
          </button>
        );
      })}
    </div>
  );
}
