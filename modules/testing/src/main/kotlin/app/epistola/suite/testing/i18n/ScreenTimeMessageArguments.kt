// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing.i18n

import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.HierarchicalMessageSource
import org.springframework.context.MessageSource
import org.springframework.context.MessageSourceResolvable
import org.springframework.context.support.AbstractApplicationContext
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * A moment handed to a message as an argument (`#{key(${run.at})}`, `UiText(key, at)`) reaches the
 * page as `MessageFormat` prints it: ISO text or the server's zone, never the reader's (ADR 0058), and
 * no template guard can see it, since the value's type is known only when the page renders. In every
 * test context the message source refuses one, so the page fails where it renders; a time in a
 * sentence goes through `epistola-web/time :: in-sentence` or a `TimedText`.
 *
 * A day (`LocalDate`) or a wall-clock time names no moment and passes. Registered for every test
 * context through `META-INF/spring.factories`.
 */
class ScreenTimeMessageArguments : ApplicationContextInitializer<ConfigurableApplicationContext> {
    override fun initialize(applicationContext: ConfigurableApplicationContext) {
        applicationContext.beanFactory.addBeanPostProcessor(
            object : BeanPostProcessor {
                override fun postProcessAfterInitialization(bean: Any, beanName: String): Any = if (beanName == AbstractApplicationContext.MESSAGE_SOURCE_BEAN_NAME && bean is MessageSource) RefusingMoments(bean) else bean
            },
        )
    }

    /**
     * [delegate], refusing a message whose arguments hold a moment. It stays hierarchical when the
     * delegate is, so a child context (the management port's) still reaches its parent's messages.
     */
    internal class RefusingMoments(private val delegate: MessageSource) : HierarchicalMessageSource {
        override fun setParentMessageSource(parent: MessageSource?) {
            (delegate as? HierarchicalMessageSource)?.setParentMessageSource(parent)
        }

        override fun getParentMessageSource(): MessageSource? = (delegate as? HierarchicalMessageSource)?.parentMessageSource

        override fun getMessage(code: String, args: Array<out Any>?, defaultMessage: String?, locale: Locale?): String? = delegate.getMessage(code, checked(code, args), defaultMessage, locale)

        override fun getMessage(code: String, args: Array<out Any>?, locale: Locale?): String = delegate.getMessage(code, checked(code, args), locale)

        override fun getMessage(resolvable: MessageSourceResolvable, locale: Locale?): String {
            checked(resolvable.codes?.firstOrNull() ?: "?", resolvable.arguments)
            return delegate.getMessage(resolvable, locale)
        }

        private fun checked(code: String, args: Array<out Any>?): Array<out Any>? {
            args?.firstOrNull { it is Instant || it is OffsetDateTime || it is ZonedDateTime || it is Date || it is Calendar }?.let {
                throw IllegalArgumentException(
                    "Message $code was given a moment (${it::class.simpleName}), which it would print unconverted: " +
                        "write the time with epistola-web/time :: in-sentence or a TimedText (ADR 0058, docs/ui-i18n.md)",
                )
            }
            return args
        }
    }
}
