export class BatchConfigurationError extends Error {
    public constructor(message: string, options?: ErrorOptions) {
        super(message, options);
        this.name = 'BatchConfigurationError';
    }
}

export class BatchSourceError extends Error {
    public constructor(message: string, options?: ErrorOptions) {
        super(message, options);
        this.name = 'BatchSourceError';
    }
}

export class BatchProtocolError extends Error {
    public constructor(message: string, options?: ErrorOptions) {
        super(message, options);
        this.name = 'BatchProtocolError';
    }
}
