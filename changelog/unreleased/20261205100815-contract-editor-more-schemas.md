---
type: feat
scopes: [editor]
audience: user
issues: [1552]
title: The visual data contract editor opens far more schemas instead of showing them read-only.
---

A schema used to open read-only as soon as one field used a keyword the visual editor could not
edit, such as `title`, `enum`, `pattern`, `maxLength` or `additionalProperties: false`. Such keywords
are now kept on their field, listed in the field panel, and saved unchanged, so the rest of the
contract stays editable. Schemas that arrive through a catalog or the REST API with references or
compositions are shown inlined, as an import would, and stored inlined only once a change is saved.
Only schemas the field list cannot show, such as several alternative branches or conditionals, still
open read-only.
