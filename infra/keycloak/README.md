# Company administration

`POST /company` requires both realm roles `HR` and `COMPANY_ADMIN`. The new company receives a generated UUID, so creation does not require an existing entry in `company_ids`.

All other `/company` operations require `HR`. Reads, updates and deactivation require the company UUID in `company_ids`; listing filters those UUIDs in the database before pagination and counting. `COMPANY_ADMIN` does not bypass company authorization or grant access to a newly created company.

For an existing realm, create the `COMPANY_ADMIN` realm role and assign it only to the HR users responsible for company provisioning. Updating the import JSON does not update an already imported realm. After creating a company, an identity administrator must add its returned UUID to the appropriate users' `company_ids` attribute. Obtain a new access token after changing roles or company assignments.

The application does not grant roles or modify Keycloak users automatically.
