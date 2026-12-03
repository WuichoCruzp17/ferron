import { NativeBatchSession } from '../../index.js';

export { batchNativeAllocatedBytes } from '../../index.js';

export interface NativeBatchWorkSession {
    nextWork(): Promise<string>;
    completeWork(completionJson: string): Promise<void>;
    failJob(code: string, message: string): Promise<void>;
    report(): Promise<string>;
    cancel(): Promise<void>;
    close(): Promise<void>;
}

export const openNativeBatchSession = (
    path: string,
    configJson: string,
): Promise<NativeBatchWorkSession> => NativeBatchSession.open(path, configJson);
