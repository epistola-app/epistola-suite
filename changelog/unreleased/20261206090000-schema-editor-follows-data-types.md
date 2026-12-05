---
type: feat
scopes: [data-contracts, catalog]
issues: [838]
title: The schema editor follows the data types a contract names.
---

A data contract field or a data type's field can be a data type: the type list offers the data
types of the catalog and of the catalogs it declares, by name. Such a field shows the data type's
fields read-only, with a link to the data type, where they are changed, and the examples are checked
against them as you edit, a value taken from a data type's example too. A contract naming data
types used to open read-only as JSON. A catalog's data type list also shows the data types of the
catalogs it declares.
