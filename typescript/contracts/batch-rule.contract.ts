import type { BatchActionType } from './batch-classification.contract.js';

export type BatchRuleCondition =
    | {
        readonly operator: 'equals' | 'notEquals' | 'startsWith' | 'endsWith' | 'contains';
        readonly field: string;
        readonly value: string;
    }
    | {
        readonly operator: 'in' | 'notIn';
        readonly field: string;
        readonly values: readonly string[];
    }
    | {
        readonly operator: 'exists' | 'notExists' | 'isEmpty' | 'isNotEmpty';
        readonly field: string;
    };

export interface BatchRule {
    readonly id: string;
    readonly condition: BatchRuleCondition;
    readonly action: BatchActionType;
}

export type BatchExecutionPolicy = 'CONTINUE_ON_ERROR' | 'FAIL_FAST';
