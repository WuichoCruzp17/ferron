
import type { CsvEncoding } from './csv-encoding.js';
import type { CsvTrim } from './csv-trim.js';
import type { CsvErrorPolicy } from './csv-error-policy.js';

/**
 * Public CSV reader configuration.
 */
export interface CsvReaderOptions {

    /**
     * Single ASCII field delimiter.
     *
     * @default ','
     */
    readonly delimiter?: string;

    /**
     * Single ASCII quote character.
     *
     * @default '"'
     */
    readonly quote?: string;

    /**
     * Optional single ASCII escape character.
     */
    readonly escape?: string;

    /**
     * Enables escaping quotes by doubling them.
     *
     * @default true
     */
    readonly doubleQuote?: boolean;

    /**
     * Indicates whether the first record contains headers.
     *
     * @default true
     */
    readonly hasHeaders?: boolean;

    /**
     * Input file encoding.
     *
     * @default CsvEncoding.Utf8
     */
    readonly encoding?: CsvEncoding;

    /**
     * Whitespace normalization policy.
     *
     * @default CsvTrim.None
     */
    readonly trim?: CsvTrim;

    /**
     * Recoverable record error policy.
     *
     * @default CsvErrorPolicy.ContinueOnError
     */
    readonly errorPolicy?: CsvErrorPolicy;

    /**
     * Maximum number of records per chunk.
     *
     * @default 1000
     */
    readonly chunkSize?: number;

    /**
     * Maximum number of columns per record.
     *
     * @default 1024
     */
    readonly maxColumns?: number;

    /**
     * Maximum field payload size in bytes.
     *
     * @default 1048576
     */
    readonly maxFieldBytes?: number;

    /**
     * Maximum record payload size in bytes.
     *
     * @default 8388608
     */
    readonly maxRecordBytes?: number;

    /**
     * Maximum normalized chunk payload size in bytes.
     *
     * @default 16777216
     */
    readonly maxChunkBytes?: number;
}
