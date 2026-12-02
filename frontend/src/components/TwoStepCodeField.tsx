import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { MAX_CODE_INPUT } from '../validation';

interface Props {
  /** The input's id; the help text gets `${id}-help`. */
  id: string;
  /** What's typed so far. */
  value: string;
  /** Called with the new text on every keystroke. */
  onChange: (value: string) => void;
}

/**
 * The "Two-step code" field the Account page asks for before a password change or account delete
 * when two-step verification is on. No number-pad hint: recovery codes have letters, and a phone
 * showing only digits would make them hard to type.
 */
export default function TwoStepCodeField({ id, value, onChange }: Props) {
  return (
    <div className="flex flex-col gap-2">
      <Label htmlFor={id}>Two-step code</Label>
      <Input id={id} type="text" autoComplete="one-time-code" autoCapitalize="none"
        spellCheck={false} maxLength={MAX_CODE_INPUT} value={value} onChange={(e) => onChange(e.target.value)}
        aria-describedby={`${id}-help`} required />
      <p id={`${id}-help`} className="text-sm text-muted-foreground">
        From your authenticator app, or one of your recovery codes.
      </p>
    </div>
  );
}
