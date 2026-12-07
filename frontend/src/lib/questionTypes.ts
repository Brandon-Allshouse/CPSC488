// The kinds of quiz question the backend writes (StudyMaterial.Type). Every kind is answered by
// picking one option, so only how it's shown differs.

export type QuestionType = 'multiple_choice' | 'true_false' | 'fill_blank';

/** How a fill-in-the-blank question marks its blank (StudyMaterial.BLANK). */
export const BLANK = '____';

/** The question's type. Missing or unknown is multiple choice, like quizzes from before types. */
export function questionType(question: { type?: string | null }): QuestionType {
  return question.type === 'true_false' || question.type === 'fill_blank' ? question.type : 'multiple_choice';
}

/** A short name for the kind, for labels like the admin quiz list. */
export const QUESTION_TYPE_LABELS: Record<QuestionType, string> = {
  multiple_choice: 'Multiple choice',
  true_false: 'True or false',
  fill_blank: 'Fill in the blank',
};
