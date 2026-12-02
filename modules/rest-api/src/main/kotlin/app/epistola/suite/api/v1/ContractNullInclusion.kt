// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.api.v1

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.stereotype.Component
import tools.jackson.databind.cfg.MapperConfig
import tools.jackson.databind.introspect.Annotated
import tools.jackson.databind.introspect.AnnotatedMember
import tools.jackson.databind.introspect.NopAnnotationIntrospector
import tools.jackson.databind.module.SimpleModule

/**
 * Leaves an optional property of a contract model out of a response when it has no value, rather
 * than writing `null`.
 *
 * The contract types most optional properties without `null` (`"description": {"type": "string"}`),
 * so `"description": null` breaks it, and a client generated from the contract may refuse it;
 * leaving the property out is what the contract allows. A required property keeps its `null`:
 * the contract makes a few required and nullable (`DeploymentDto.version` for a draft), and leaving
 * those out would break it the other way. The generated models mark required properties with
 * `@JsonProperty(required = true)`, which is what this reads.
 *
 * Applies only to the contract's models (`app.epistola.api.model`), which only this module uses.
 */
@Component
class ContractNullInclusionModule : SimpleModule("epistola-contract-null-inclusion") {
    override fun setupModule(context: SetupContext) {
        super.setupModule(context)
        context.insertAnnotationIntrospector(ContractNullInclusion)
    }
}

internal object ContractNullInclusion : NopAnnotationIntrospector() {
    private const val CONTRACT_MODEL_PACKAGE = "app.epistola.api.model"
    private val OMIT_NULL: JsonInclude.Value = JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.NON_NULL)

    private fun readResolve(): Any = ContractNullInclusion

    override fun findPropertyInclusion(config: MapperConfig<*>, a: Annotated): JsonInclude.Value {
        val member = a as? AnnotatedMember ?: return JsonInclude.Value.empty()
        if (member.declaringClass.packageName != CONTRACT_MODEL_PACKAGE) return JsonInclude.Value.empty()
        return if (member.getAnnotation(JsonProperty::class.java)?.required == true) JsonInclude.Value.empty() else OMIT_NULL
    }
}
