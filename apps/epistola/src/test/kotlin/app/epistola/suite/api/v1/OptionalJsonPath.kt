// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import com.jayway.jsonpath.Configuration
import com.jayway.jsonpath.JsonPath
import com.jayway.jsonpath.Option

private val LEAF_TO_NULL: Configuration = Configuration.defaultConfiguration().addOptions(Option.DEFAULT_PATH_LEAF_TO_NULL)

/**
 * Reads [path] from a REST response, an optional property it leaves out reading as `null`. A
 * response omits an optional property without a value rather than writing `null`
 * ([ContractNullInclusionModule]), so a plain [JsonPath.read] would throw on it, and a `[*]` over
 * a list would skip it and shift the rest.
 */
internal fun <T> readOptional(json: String, path: String): T = JsonPath.using(LEAF_TO_NULL).parse(json).read(path)
