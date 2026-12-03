
/**
 * Controls whitespace normalization.
 */
export const CsvTrim = {
    None: 'None',
    Headers: 'Headers',
    Fields: 'Fields',
    All: 'All',
} as const;

export type CsvTrim =
    typeof CsvTrim[keyof typeof CsvTrim];
