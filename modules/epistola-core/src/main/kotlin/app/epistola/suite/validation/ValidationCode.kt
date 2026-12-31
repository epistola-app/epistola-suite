// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.validation

/**
 * Machine-readable identity for a [ValidationException].
 *
 * These codes used to live as `SCREAMING_SNAKE:` prefixes inside the human
 * message string, which forced consumers (notably the editor) to recover them
 * by regex. They are now a first-class field on [ValidationException]; the
 * message carries only human-readable text.
 *
 * [wire] is the stable string emitted on every surface (REST `ApiExceptionHandler`,
 * the UI draft-save route). It is deliberately decoupled from [name] so the
 * eventual move to RFC 9457 `application/problem+json` can derive a stable
 * `type` URI from it (e.g. `https://errors.epistola.app/<kebab(wire)>`) without
 * another rename. [GENERIC] keeps the historical `"VALIDATION_ERROR"` wire value
 * so the ~80 non-coded validation sites keep their existing contract unchanged.
 */
enum class ValidationCode(val wire: String) {
    /** No specific domain code — generic command/field validation failure. */
    GENERIC("VALIDATION_ERROR"),

    // Data contract authoring.
    DATA_EXAMPLE_REQUIRED("DATA_EXAMPLE_REQUIRED"),
    DATA_CONTRACT_SCHEMA_INVALID("DATA_CONTRACT_SCHEMA_INVALID"),

    // Node parameter bindings (cross-document + structural shape).
    NODE_PARAMETER_BINDING_UNKNOWN("NODE_PARAMETER_BINDING_UNKNOWN"),
    NODE_PARAMETER_BINDING_SYNTAX_INVALID("NODE_PARAMETER_BINDING_SYNTAX_INVALID"),
    NODE_PARAMETER_BINDING_MISSING_REQUIRED("NODE_PARAMETER_BINDING_MISSING_REQUIRED"),
    NODE_PARAMETER_BINDINGS_INVALID_SHAPE("NODE_PARAMETER_BINDINGS_INVALID_SHAPE"),
    NODE_PARAMETER_BINDING_NAME_INVALID("NODE_PARAMETER_BINDING_NAME_INVALID"),
    NODE_PARAMETER_BINDING_EMPTY("NODE_PARAMETER_BINDING_EMPTY"),
    NODE_PARAMS_ALIAS_RESERVED("NODE_PARAMS_ALIAS_RESERVED"),

    // Parameter schema declaration.
    PARAMETER_SCHEMA_INVALID_TYPE("PARAMETER_SCHEMA_INVALID_TYPE"),
    PARAMETER_REQUIRED_UNKNOWN("PARAMETER_REQUIRED_UNKNOWN"),
    PARAMETER_NAME_INVALID("PARAMETER_NAME_INVALID"),
    PARAMETER_NAME_RESERVED("PARAMETER_NAME_RESERVED"),
    PARAMETER_TYPE_UNSUPPORTED("PARAMETER_TYPE_UNSUPPORTED"),

    /** Uploading a non-image through the images API, which accepts images only. */
    IMAGE_MEDIA_TYPE_UNSUPPORTED("IMAGE_MEDIA_TYPE_UNSUPPORTED"),
    PARAMETER_DEFAULT_TYPE_MISMATCH("PARAMETER_DEFAULT_TYPE_MISMATCH"),

    // Placeholders / stencil structure.
    PLACEHOLDER_NAME_DUPLICATE("PLACEHOLDER_NAME_DUPLICATE"),
    PLACEHOLDER_NAME_INVALID("PLACEHOLDER_NAME_INVALID"),
    PLACEHOLDER_NESTED_DEFINITION("PLACEHOLDER_NESTED_DEFINITION"),
    PLACEHOLDER_OUTSIDE_STENCIL("PLACEHOLDER_OUTSIDE_STENCIL"),
    STENCIL_NESTING_DEPTH_EXCEEDED("STENCIL_NESTING_DEPTH_EXCEEDED"),
    STENCIL_RECURSION("STENCIL_RECURSION"),
    STENCIL_REFERENCE_INVALID("STENCIL_REFERENCE_INVALID"),
    STENCIL_REFERENCE_NOT_FOUND("STENCIL_REFERENCE_NOT_FOUND"),

    // Catalog identity (contract ADR 0003).
    CATALOG_NAMESPACE_INVALID("CATALOG_NAMESPACE_INVALID"),

    // Namespaces granted to tenants (ADR 0034, sections 3 and 7).

    /** The tenant does not hold the namespace a catalog is named, or released, in. */
    CATALOG_NAMESPACE_NOT_HELD("CATALOG_NAMESPACE_NOT_HELD"),

    /** A new catalog names no namespace, and the tenant holds none or several to choose from. */
    CATALOG_NAMESPACE_REQUIRED("CATALOG_NAMESPACE_REQUIRED"),

    /** The tenant holds the namespace under another authority already (ADR 0034, section 2). */
    CATALOG_NAMESPACE_TAKEN("CATALOG_NAMESPACE_TAKEN"),

    /** Catalogs of the tenant are named in the namespace, so it is not removed. */
    CATALOG_NAMESPACE_IN_USE("CATALOG_NAMESPACE_IN_USE"),

    /** A catalog in the `local` registry never leaves the organisation. */
    CATALOG_REGISTRY_LOCAL("CATALOG_REGISTRY_LOCAL"),

    /** A catalog key names several catalogs of the tenant, and nothing said which namespace (ADR 0034, phase 4). */
    CATALOG_KEY_AMBIGUOUS("CATALOG_KEY_AMBIGUOUS"),

    // Declared catalog dependencies (contract ADR 0003).
    CATALOG_DEPENDENCY_INVALID("CATALOG_DEPENDENCY_INVALID"),
    CATALOG_DEPENDENCY_UNRESOLVED("CATALOG_DEPENDENCY_UNRESOLVED"),

    /** A write would make a version name a resource nothing it reads has (`DraftReferenceGuard`). */
    CATALOG_REFERENCE_UNRESOLVED("CATALOG_REFERENCE_UNRESOLVED"),

    /**
     * A write would make a version use a resource of a catalog it does not declare: declaring it is
     * the step before using it (contract ADR 0003, `DraftReferenceGuard`).
     */
    CATALOG_NOT_DECLARED("CATALOG_NOT_DECLARED"),

    /**
     * A catalog Epistola supplies (the system catalog, a bundled one) cannot be marked never to be
     * shared with a catalog mirror: every release that depends on it would stay home (ADR 0051).
     */
    SUPPLIED_CATALOG_NOT_WITHHELD("SUPPLIED_CATALOG_NOT_WITHHELD"),

    // Ready marks (contract ADR 0002).
    CATALOG_RESOURCES_NOT_READY("CATALOG_RESOURCES_NOT_READY"),

    // Page header and footer placement.
    PAGEBAND_NESTED("PAGEBAND_NESTED"),

    /** No longer emitted: page headers are unlimited (#1020). Kept because clients may match on it. */
    @Deprecated("No longer emitted since page headers may appear in any number (#1020).")
    PAGEHEADER_TOO_MANY("PAGEHEADER_TOO_MANY"),

    /** No longer emitted: page headers may sit anywhere (#1020). Kept because clients may match on it. */
    @Deprecated("No longer emitted since page headers may sit anywhere in the flow (#1020).")
    PAGEHEADER_ROOT_MISSING("PAGEHEADER_ROOT_MISSING"),

    /** No longer emitted: page headers may sit anywhere (#1020). Kept because clients may match on it. */
    @Deprecated("No longer emitted since page headers may sit anywhere in the flow (#1020).")
    PAGEHEADER_NOT_AT_ROOT("PAGEHEADER_NOT_AT_ROOT"),

    // Template document graph structure.
    TEMPLATE_GRAPH_INVALID("TEMPLATE_GRAPH_INVALID"),
    TEMPLATE_NODE_TYPE_UNSUPPORTED("TEMPLATE_NODE_TYPE_UNSUPPORTED"),
    TEMPLATE_SLOT_INVALID("TEMPLATE_SLOT_INVALID"),
    TEMPLATE_CHILD_TYPE_NOT_ALLOWED("TEMPLATE_CHILD_TYPE_NOT_ALLOWED"),
    TEMPLATE_NODE_PROPERTY_INVALID("TEMPLATE_NODE_PROPERTY_INVALID"),
    TEMPLATE_STYLE_UNKNOWN("TEMPLATE_STYLE_UNKNOWN"),
    TEMPLATE_STYLE_NOT_APPLICABLE("TEMPLATE_STYLE_NOT_APPLICABLE"),
    TEMPLATE_STYLE_PRESET_UNKNOWN("TEMPLATE_STYLE_PRESET_UNKNOWN"),
    TEMPLATE_THEME_NOT_FOUND("TEMPLATE_THEME_NOT_FOUND"),
    TEMPLATE_EXPRESSION_INVALID("TEMPLATE_EXPRESSION_INVALID"),

    // Catalog publication to Epistola Exchange.
    PUBLICATION_UNAVAILABLE("PUBLICATION_UNAVAILABLE"),
    PUBLICATION_FORBIDDEN_BY_POLICY("PUBLICATION_FORBIDDEN_BY_POLICY"),
    PUBLICATION_NO_RELEASE("PUBLICATION_NO_RELEASE"),
    PUBLICATION_REJECTED("PUBLICATION_REJECTED"),
    PUBLICATION_ARCHIVE_MISSING("PUBLICATION_ARCHIVE_MISSING"),
    EXCHANGE_NAMESPACE_UNAVAILABLE("EXCHANGE_NAMESPACE_UNAVAILABLE"),
    EXCHANGE_AUTHORIZATION_INVALID("EXCHANGE_AUTHORIZATION_INVALID"),
    EXCHANGE_CONNECTION_NOT_ACTIVE("EXCHANGE_CONNECTION_NOT_ACTIVE"),
    EXCHANGE_ORGANIZATION_CHANGED("EXCHANGE_ORGANIZATION_CHANGED"),
    EXCHANGE_NAMESPACE_LOCKED("EXCHANGE_NAMESPACE_LOCKED"),
    PUBLICATION_NOT_CANCELLABLE("PUBLICATION_NOT_CANCELLABLE"),

    // Installing a catalog from Epistola Exchange.
    EXCHANGE_INSTALL_UNAVAILABLE("EXCHANGE_INSTALL_UNAVAILABLE"),
    EXCHANGE_CATALOG_KEY_TAKEN("EXCHANGE_CATALOG_KEY_TAKEN"),
    EXCHANGE_RELEASE_UNAVAILABLE("EXCHANGE_RELEASE_UNAVAILABLE"),
    EXCHANGE_ARCHIVE_REJECTED("EXCHANGE_ARCHIVE_REJECTED"),

    // Moving catalog releases through a container registry (alpha, ADR 0032).
    REGISTRY_UNKNOWN("REGISTRY_UNKNOWN"),
    REGISTRY_REFERENCE_INVALID("REGISTRY_REFERENCE_INVALID"),
    REGISTRY_TAG_TAKEN("REGISTRY_TAG_TAKEN"),
    REGISTRY_RELEASE_UNAVAILABLE("REGISTRY_RELEASE_UNAVAILABLE"),
    REGISTRY_ARCHIVE_REJECTED("REGISTRY_ARCHIVE_REJECTED"),
    REGISTRY_CATALOG_KEY_TAKEN("REGISTRY_CATALOG_KEY_TAKEN"),

    /**
     * A catalog or code-list source URL Epistola will not read: a `classpath:` URL, a `file:` path
     * outside `epistola.catalog.file-roots`, a non-public address, or a scheme that is not allowed.
     */
    SOURCE_URL_NOT_ALLOWED("SOURCE_URL_NOT_ALLOWED"),

    /**
     * An interactive generation request's `returnUrl` or link is not on an origin this installation
     * allows for the calling application (contract ADR 0011, `url-not-allowed`).
     */
    URL_NOT_ALLOWED("URL_NOT_ALLOWED"),

    /**
     * An interactive generation request that needs a person (`trigger: always`, or `incomplete` with
     * incomplete data) when no form can be served: the installation has no public base URL, or the
     * tenant has the feature off (contract 2.2, `interactive-generation-unavailable`).
     */
    INTERACTIVE_GENERATION_UNAVAILABLE("INTERACTIVE_GENERATION_UNAVAILABLE"),

    /**
     * A number above a maximum the installation sets, such as an interactive request's expiry above
     * `epistola.generation.interactive.max-expiry`. The contract's constraint code `maximum`, which a
     * domain rule reuses when the bound is the installation's rather than the schema's.
     */
    MAXIMUM("MAXIMUM"),

    /**
     * A list or object with more entries than a domain rule allows, such as a generation request's
     * `context` above 25 members: the contract's constraint code `max-items`.
     */
    MAX_ITEMS("MAX_ITEMS"),

    /** A text longer than a domain rule allows, such as a `context` key or value: the constraint code `max-length`. */
    MAX_LENGTH("MAX_LENGTH"),

    /** A text that does not have the form a domain rule asks, such as a `context` key, or a `context` value with a NUL: the constraint code `pattern`. */
    PATTERN("PATTERN"),

    /**
     * A generation request's `context` is over 3072 bytes of UTF-8, its keys and values together
     * (contract 2.2, `context-too-large`). Nothing is cut off.
     */
    CONTEXT_TOO_LARGE("CONTEXT_TOO_LARGE"),

    /**
     * A new resource key is one of the suite's reserved words (`NewResourceKeys`). Not registered by
     * the contract yet, so the API sends it as a plain validation error.
     */
    KEY_RESERVED("KEY_RESERVED"),

    /**
     * A new resource key breaks the contract's format (`NewResourceKeys`), so its catalog could not
     * be released. Not registered by the contract yet, so the API sends it as a plain validation error.
     */
    KEY_FORMAT_INVALID("KEY_FORMAT_INVALID"),

    // Data types (contract ADR 0009). The wire value is the catalog validator's own code. Not
    // registered for the API yet, so the API sends them as a plain validation error.
    SCHEMA_REFERENCE_EXTERNAL("CATALOG_SCHEMA_REFERENCE_EXTERNAL"),
    SCHEMA_REFERENCE_FRAGMENT("CATALOG_SCHEMA_REFERENCE_FRAGMENT"),
    SCHEMA_REFERENCE_INVALID("CATALOG_SCHEMA_REFERENCE_INVALID"),
    SCHEMA_PROPERTY_RESERVED("CATALOG_SCHEMA_PROPERTY_RESERVED"),
    SCHEMA_DIALECT_UNSUPPORTED("CATALOG_SCHEMA_DIALECT_UNSUPPORTED"),
    DATA_TYPE_CYCLE("CATALOG_DATA_TYPE_CYCLE"),
    THEME_BASE_CYCLE("CATALOG_THEME_BASE_CYCLE"),
    THEME_BASES_TOO_MANY("CATALOG_THEME_BASES_TOO_MANY"),
    DATA_TYPE_MISSING("CATALOG_DATA_TYPE_MISSING"),
    DEPENDENCY_CATALOG_UNDECLARED("CATALOG_DEPENDENCY_CATALOG_UNDECLARED"),
    DATA_TYPE_ID_PRESENT("CATALOG_DATA_TYPE_ID_PRESENT"),
    DATA_TYPE_SCHEMA_INVALID("CATALOG_DATA_TYPE_SCHEMA_INVALID"),
    DATA_TYPE_EXAMPLE_INVALID("CATALOG_DATA_TYPE_EXAMPLE_INVALID"),
    DATA_TYPE_EXAMPLE_KEY_INVALID("CATALOG_DATA_TYPE_EXAMPLE_KEY_INVALID"),
    DATA_TYPE_EXAMPLE_KEY_DUPLICATE("CATALOG_DATA_TYPE_EXAMPLE_KEY_DUPLICATE"),
    DATA_TYPE_EXAMPLE_NAME_DUPLICATE("CATALOG_DATA_TYPE_EXAMPLE_NAME_DUPLICATE"),
    DATA_EXAMPLE_REFERENCE_INVALID("CATALOG_DATA_EXAMPLE_REFERENCE_INVALID"),
    DATA_EXAMPLE_MISSING("CATALOG_DATA_EXAMPLE_MISSING"),
    DATA_EXAMPLE_CYCLE("CATALOG_DATA_EXAMPLE_CYCLE"),

    // Standard texts (docs/standard-texts.md, alpha): a text, and a template field offering texts.
    TEXT_CONTENT_INVALID("CATALOG_TEXT_CONTENT_INVALID"),
    TEXT_ALTERNATIVE_INVALID("CATALOG_TEXT_ALTERNATIVE_INVALID"),
    TEXT_ALTERNATIVE_AMBIGUOUS("CATALOG_TEXT_ALTERNATIVE_AMBIGUOUS"),
    TEXT_ROLE_TYPE_INVALID("CATALOG_TEXT_ROLE_TYPE_INVALID"),
    TEXT_PLACEHOLDER_INVALID("CATALOG_TEXT_PLACEHOLDER_INVALID"),
    TEMPLATE_TEXT_FIELD_INVALID("CATALOG_TEMPLATE_TEXT_FIELD_INVALID"),
    TEMPLATE_TEXT_VALUE_INVALID("CATALOG_TEMPLATE_TEXT_VALUE_INVALID"),
    TEXT_OFFER_MISPLACED("CATALOG_TEXT_OFFER_MISPLACED"),

    /**
     * Text options were asked for, or a letter named a standard text, while the tenant has the
     * standard-texts feature off. Suite's own code, not one the contract registers, so the API sends
     * the entry without it.
     */
    STANDARD_TEXTS_UNAVAILABLE("STANDARD_TEXTS_UNAVAILABLE"),

    /**
     * Text options were asked for a field that offers no texts in the template's data contract.
     * Suite's own code, not one the contract registers.
     */
    TEXT_FIELD_INVALID("TEXT_FIELD_INVALID"),

    /** A rich-text value holds a `blank` node no one filled in (contract 2.2, `text-blank-unfilled`). */
    TEXT_BLANK_UNFILLED("TEXT_BLANK_UNFILLED"),

    /**
     * A rich-text value holds a `value` node of a placeholder that must have a value, and the data
     * gives none (contract 2.2, `text-value-missing`).
     */
    TEXT_VALUE_MISSING("TEXT_VALUE_MISSING"),

    /**
     * A rich-text value holds a `value` node the release cannot fill in: its text or placeholder is
     * not there, or the field's offer does not bind its role (contract 2.2, `text-value-unknown`).
     */
    TEXT_VALUE_UNKNOWN("TEXT_VALUE_UNKNOWN"),
    RESOURCE_METADATA_INVALID("CATALOG_RESOURCE_METADATA_INVALID"),

    // Cluster operations.
    CLUSTER_NODE_NOT_FOUND("CLUSTER_NODE_NOT_FOUND"),
    CLUSTER_NODE_NOT_FORGETTABLE("CLUSTER_NODE_NOT_FORGETTABLE"),
}
