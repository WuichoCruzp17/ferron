export type BatchFailureStage =
    | "SOURCE_INGESTION"
    | "BUSINESS_RULE"
    | "DB_EXECUTION"
    | "API_EXECUTION"
    | "JOB";

export type BatchExecutionStatus =
    | "COMPLETED"
    | "PARTIAL_SUCCESS"
    | "FAILED"
    | "CANCELLED"
    | "FAILED_ROLLED_BACK";

export interface BatchExecutionMetrics {
    readonly totalRead: number;
    readonly validCount: number;
    readonly insertedCount: number;
    readonly updatedCount: number;
    readonly upsertedCount: number;
    readonly apiDispatchedCount: number;
    readonly rejectedCount: number;
    readonly failedCount: number;
    readonly unknownCount: number;
    readonly undispatchedCount: number;
    readonly undeliveredSourceCount: number;
    readonly chunksProcessed: number;
    readonly chunksSucceeded: number;
    readonly chunksFailed: number;
}

export type BatchItemOutcomeStatus =
    | "SUCCEEDED"
    | "FAILED"
    | "REJECTED"
    | "UNDISPATCHED"
    | "UNKNOWN";

export interface BatchSourcePosition {
    readonly recordNumber: bigint;
    readonly lineStart: bigint;
    readonly lineEnd: bigint;
    readonly byteOffset: bigint;
}

export interface BatchStructuredError {
    readonly stage: BatchFailureStage;
    readonly code: string;
    readonly message: string;
}

export interface BatchItemOutcome {
    readonly recordIndex: number;
    readonly sourceLine?: number;
    readonly sourcePosition?: BatchSourcePosition;
    readonly recordIdentifier?: Readonly<Record<string, unknown>>;
    readonly action?: "INSERT" | "UPDATE" | "UPSERT" | "API" | "REJECT";
    readonly status: BatchItemOutcomeStatus;
    readonly errors: readonly BatchStructuredError[];
}

export interface BatchExecutionError extends BatchStructuredError {
    readonly scope: "CHUNK" | "JOB";
    readonly chunkId?: string;
}

export interface BatchChunkOutcome {
    readonly chunkId: string;
    readonly action: Exclude<"INSERT" | "UPDATE" | "UPSERT" | "API" | "REJECT", "REJECT">;
    readonly status: "SUCCEEDED" | "FAILED" | "UNKNOWN" | "UNDISPATCHED";
    readonly itemCount: number;
    readonly affectedRows?: number;
    readonly resultCount?: number;
    readonly result?: unknown;
}

export interface BatchExecutionReport {
    readonly status: BatchExecutionStatus;
    readonly durationMs: number;
    readonly metrics: BatchExecutionMetrics;
    readonly items: readonly BatchItemOutcome[];
    readonly errors: readonly BatchExecutionError[];
    readonly chunks: readonly BatchChunkOutcome[];
    readonly cancellationReason?: unknown;
}
