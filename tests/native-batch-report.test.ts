import { describe, expect, it } from 'vitest';

import { BatchProtocolError } from '../typescript/errors/batch-errors.js';
import { decodeNextWork, decodeReport } from '../typescript/native/native-batch-report.js';

describe('native batch JSON protocol', () => {
    it('decodes a serialized scheduler state', () => {
        expect(decodeNextWork('{"state":"waiting"}')).toEqual({ state: 'waiting' });
    });

    it.each([decodeNextWork, decodeReport])('preserves the cause of malformed JSON', (decode) => {
        expect(() => decode('{')).toThrow(expect.objectContaining({
            name: 'BatchProtocolError',
            cause: expect.any(SyntaxError),
        }));
    });

    it.each([decodeNextWork, decodeReport])('rejects JSON arrays as protocol envelopes', (decode) => {
        expect(() => decode('[]')).toThrow(BatchProtocolError);
    });
});
