import { afterEach, describe, expect, it, vi } from 'vitest';
import { requestReauth, setReauthPrompt } from './reauth';

afterEach(() => setReauthPrompt(null));

describe('requestReauth', () => {
  it('resolves false when nothing can show the prompt', async () => {
    await expect(requestReauth()).resolves.toBe(false);
  });

  it('shares one prompt between requests that fail at the same time', async () => {
    let finish: (ok: boolean) => void = () => undefined;
    const prompt = vi.fn(() => new Promise<boolean>((resolve) => { finish = resolve; }));
    setReauthPrompt(prompt);
    const both = Promise.all([requestReauth(), requestReauth()]);
    finish(true);
    await expect(both).resolves.toEqual([true, true]);
    expect(prompt).toHaveBeenCalledTimes(1);
    // A later request opens a new prompt.
    const again = requestReauth();
    finish(false);
    await expect(again).resolves.toBe(false);
    expect(prompt).toHaveBeenCalledTimes(2);
  });
});
