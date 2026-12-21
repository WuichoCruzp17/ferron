CREATE TABLE public.ferron_customers_stage (
    source_index bigint PRIMARY KEY,
    customer_id text NOT NULL,
    first_name text NOT NULL,
    last_name text NOT NULL,
    company text NOT NULL,
    city text NOT NULL,
    country text NOT NULL,
    phone_1 text NOT NULL,
    phone_2 text NOT NULL,
    email text NOT NULL,
    subscription_date date NOT NULL,
    website text NOT NULL
);
