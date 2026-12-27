package dev.huecoder.md3agent.core

interface CoreLogger {
    fun info(tag: String, message: String)

    fun warn(tag: String, message: String, error: Throwable? = null)

    fun error(tag: String, message: String, error: Throwable? = null)

    object NoOp : CoreLogger {
        override fun info(tag: String, message: String) = Unit
        override fun warn(tag: String, message: String, error: Throwable?) = Unit
        override fun error(tag: String, message: String, error: Throwable?) = Unit
    }

    object Stderr : CoreLogger {
        override fun info(tag: String, message: String) {
            System.err.println("I/$tag: $message")
        }

        override fun warn(tag: String, message: String, error: Throwable?) {
            System.err.println("W/$tag: $message${error?.let { " (${it.javaClass.simpleName}: ${it.message})" }.orEmpty()}")
        }

        override fun error(tag: String, message: String, error: Throwable?) {
            System.err.println("E/$tag: $message${error?.let { " (${it.javaClass.simpleName}: ${it.message})" }.orEmpty()}")
        }
    }
}
