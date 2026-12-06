// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

import type { ReachableDataTypes } from './data-types.js';

/** letters declares shared, which declares common: an address with a postcode from another catalog. */
export const REACH: ReachableDataTypes = {
  root: 'letters-draft',
  catalogs: {
    'letters-draft': {
      catalog: { registry: null, namespace: 'acme', key: 'letters', version: null },
      name: 'Letters',
      dataTypes: [
        {
          key: 'salutation',
          name: 'Salutation',
          schema: { type: 'string', enum: ['Dear', 'Hello'] },
          dataExamples: [],
          href: '/tenants/t/catalogs/acme/letters/data-types/salutation',
        },
      ],
      dependencies: { shared: 'shared-1', gone: null },
    },
    'shared-1': {
      catalog: { registry: null, namespace: 'acme', key: 'shared', version: '1.0.0' },
      name: 'Shared',
      dataTypes: [
        {
          key: 'address',
          name: 'Address',
          schema: {
            type: 'object',
            properties: {
              city: { type: 'string' },
              postcode: { $ref: 'epistola:dataType/common/postcode' },
            },
            required: ['city'],
          },
          dataExamples: [
            { key: 'utrecht', name: 'Utrecht', data: { city: 'Utrecht', postcode: '3511 AB' } },
          ],
          href: '/tenants/t/catalogs/acme/shared/data-types/address',
        },
      ],
      dependencies: { common: 'common-2' },
    },
    'common-2': {
      catalog: { registry: null, namespace: 'acme', key: 'common', version: '2.0.0' },
      name: 'Common',
      dataTypes: [
        {
          key: 'postcode',
          name: 'Postcode',
          schema: { type: 'string', maxLength: 7 },
          dataExamples: [],
          href: '/tenants/t/catalogs/acme/common/data-types/postcode',
        },
      ],
      dependencies: {},
    },
  },
};

/** [REACH], with a data type in letters that rejects the fields it does not name. */
export const REACH_WITH_CLOSED: ReachableDataTypes = {
  ...REACH,
  catalogs: {
    ...REACH.catalogs,
    'letters-draft': {
      ...REACH.catalogs['letters-draft'],
      dataTypes: [
        ...REACH.catalogs['letters-draft'].dataTypes,
        {
          key: 'person',
          name: 'Person',
          schema: {
            type: 'object',
            properties: { name: { type: 'string' } },
            additionalProperties: false,
          },
          dataExamples: [],
          href: '/tenants/t/catalogs/acme/letters/data-types/person',
        },
      ],
    },
  },
};
