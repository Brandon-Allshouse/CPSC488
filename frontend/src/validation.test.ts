import { describe, expect, it } from 'vitest';
import {
  MAX_CODE_INPUT,
  parseYoutubeId,
  passwordLength,
  validateAppCode,
  validateEmail,
  validateNewPassword,
  validateRecoveryCode,
  validateTwoStepCode,
  validateUsername,
} from './validation';

describe('passwordLength', () => {
  it('counts each emoji as one character', () => {
    expect(passwordLength('🦉🐙🦊')).toBe(3);
  });

  it('counts an accented letter the same no matter how it was typed', () => {
    // é as one character vs e + an accent mark
    expect(passwordLength('café')).toBe(passwordLength('café'));
  });
});

describe('validateEmail', () => {
  it('accepts a normal email', () => {
    expect(validateEmail('test@sru.edu')).toBeNull();
  });

  it('ignores spaces around it', () => {
    expect(validateEmail('  test@sru.edu  ')).toBeNull();
  });

  it('says when the email is missing', () => {
    expect(validateEmail('   ')).toBe('Email is required.');
  });

  it('rejects emails that are not valid', () => {
    expect(validateEmail('testuser')).not.toBeNull();
    expect(validateEmail('test@sru')).not.toBeNull();
    expect(validateEmail('test @sru.edu')).not.toBeNull();
  });

  it('rejects emails over 254 characters', () => {
    expect(validateEmail('a'.repeat(250) + '@sru.edu')).not.toBeNull();
  });
});

describe('validateUsername', () => {
  it('accepts letters, numbers and underscores', () => {
    expect(validateUsername('test_user_2')).toBeNull();
  });

  it('rejects usernames that are too short or too long', () => {
    expect(validateUsername('ab')).not.toBeNull();
    expect(validateUsername('a'.repeat(31))).not.toBeNull();
  });

  it('rejects spaces and symbols', () => {
    expect(validateUsername('test user')).not.toBeNull();
    expect(validateUsername('test-user')).not.toBeNull();
  });
});

describe('validateNewPassword', () => {
  it('needs at least 15 characters', () => {
    expect(validateNewPassword('fourteen chars')).not.toBeNull();
    expect(validateNewPassword('fifteen chars!!')).toBeNull();
  });

  it('allows up to 128 characters', () => {
    expect(validateNewPassword('a'.repeat(128))).toBeNull();
    expect(validateNewPassword('a'.repeat(129))).not.toBeNull();
  });

  it('does not require numbers or symbols', () => {
    expect(validateNewPassword('just some lowercase words')).toBeNull();
  });
});

describe('parseYoutubeId', () => {
  it('accepts a bare video id', () => {
    expect(parseYoutubeId(' dQw4w9WgXcQ ')).toBe('dQw4w9WgXcQ');
  });

  it('reads the id out of the usual YouTube links', () => {
    expect(parseYoutubeId('https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=30s')).toBe('dQw4w9WgXcQ');
    expect(parseYoutubeId('youtube.com/watch?v=dQw4w9WgXcQ')).toBe('dQw4w9WgXcQ');
    expect(parseYoutubeId('https://youtu.be/dQw4w9WgXcQ?si=abc')).toBe('dQw4w9WgXcQ');
    expect(parseYoutubeId('https://m.youtube.com/shorts/dQw4w9WgXcQ')).toBe('dQw4w9WgXcQ');
    expect(parseYoutubeId('https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ')).toBe('dQw4w9WgXcQ');
  });

  it('rejects other sites and things that are not video ids', () => {
    expect(parseYoutubeId('https://evil.example/watch?v=dQw4w9WgXcQ')).toBeNull();
    expect(parseYoutubeId('https://www.youtube.com/watch?v=short')).toBeNull();
    expect(parseYoutubeId('https://www.youtube.com/@SomeChannel')).toBeNull();
    expect(parseYoutubeId('not a link')).toBeNull();
    expect(parseYoutubeId('')).toBeNull();
  });

  it('rejects javascript: and other non-web links even when the host looks like YouTube', () => {
    expect(parseYoutubeId('javascript://www.youtube.com/watch?v=dQw4w9WgXcQ')).toBeNull();
    expect(parseYoutubeId('ftp://youtube.com/watch?v=dQw4w9WgXcQ')).toBeNull();
    expect(parseYoutubeId('http://www.youtube.com/watch?v=dQw4w9WgXcQ')).toBe('dQw4w9WgXcQ');
  });

  it('rejects look-alike hosts', () => {
    expect(parseYoutubeId('https://youtube.com.evil.example/watch?v=dQw4w9WgXcQ')).toBeNull();
    expect(parseYoutubeId('https://notyoutube.com/watch?v=dQw4w9WgXcQ')).toBeNull();
  });
});

describe('validateAppCode', () => {
  it('accepts 6 digits, with the space apps show in the middle', () => {
    expect(validateAppCode('123456')).toBeNull();
    expect(validateAppCode('123 456')).toBeNull();
    expect(validateAppCode(' 012345 ')).toBeNull();
  });

  it.each([
    ['empty', ''],
    ['only spaces', '   '],
    ['letters', 'abcdef'],
    ['a letter among digits', '12o456'],
    ['a decimal', '123.45'],
    ['a minus sign', '-12345'],
    ['too short', '12345'],
    ['too long', '1234567'],
    ['a huge number', '9'.repeat(400)],
    ['an exponent', '1e5000'],
    ['full-width digits', '１２３４５６'],
  ])('refuses %s', (_, typed) => {
    expect(validateAppCode(typed)).toBe('Enter the 6-digit code from your app.');
  });
});

describe('validateRecoveryCode', () => {
  it('accepts a code however it was typed: dashes, spaces or none, any case', () => {
    expect(validateRecoveryCode('abcd-efgh-ijkl-mnop-qrst-uvwx')).toBeNull();
    expect(validateRecoveryCode('ABCD EFGH IJKL MNOP QRST UVWX')).toBeNull();
    expect(validateRecoveryCode('abcdefghijklmnopqrstuvwx')).toBeNull();
    expect(validateRecoveryCode('2345-6723-4567-2345-6723-4567')).toBeNull();
  });

  it('asks for one when the box is empty or only spaces', () => {
    expect(validateRecoveryCode('')).toBe('Enter one of your recovery codes.');
    expect(validateRecoveryCode('   ')).toBe('Enter one of your recovery codes.');
  });

  it.each([
    ['too short', 'abcd-efgh'],
    ['digits outside 2-7', 'abcd-efgh-ijkl-mnop-qrst-uvw1'],
    ['symbols', 'abcd-efgh-ijkl-mnop-qrst-uv!x'],
    ['longer than the backend reads', `abcd-efgh-ijkl-mnop-qrst-uvwx${' '.repeat(MAX_CODE_INPUT)}`],
  ])('refuses one that is %s, with an example', (_, typed) => {
    expect(validateRecoveryCode(typed)).toContain('abcd-efgh-ijkl-mnop-qrst-uvwx');
  });
});

describe('validateTwoStepCode', () => {
  it('takes either kind of code', () => {
    expect(validateTwoStepCode('123 456')).toBeNull();
    expect(validateTwoStepCode('abcd-efgh-ijkl-mnop-qrst-uvwx')).toBeNull();
  });

  it('asks for a code when there is none', () => {
    expect(validateTwoStepCode('  ')).toBe('Enter the code from your authenticator app, or a recovery code.');
  });

  it('checks digits as an app code', () => {
    expect(validateTwoStepCode('12345')).toBe('Enter the 6-digit code from your app.');
  });

  it.each(['12.456', '-123456', '12a456', 'hello'])('refuses %j and says what either kind looks like', (typed) => {
    const problem = validateTwoStepCode(typed);
    expect(problem).toContain('6-digit code from your app');
    expect(problem).toContain('abcd-efgh-ijkl-mnop-qrst-uvwx');
  });
});

