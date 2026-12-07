---
type: feat
scopes: [demo]
issues: [838]
title: The demo catalog shows a data type in use.
---

The demo catalog (6.13.0, wire version 9) has a Postal address data type with two examples. The
Simple Letter's sender and recipient are that data type, and its sample letter takes its sender
from one of the data type's examples. Its recipient is drawn by the Postal Address Block, a stencil whose
parameters are that data type (6.15.0).
