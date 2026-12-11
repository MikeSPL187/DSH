package com.dsh.runtime.host

/**
 * Вычистка секретов из текста, который уходит из приложения или показывается на экране:
 * журнал Host, текст ошибки, экспорт диагностики, «Скопировать отчёт».
 *
 * Одни правила для всех мест: раньше журнал Host чистился только от `token=`, и API-ключ,
 * заголовок Authorization или переменная окружения с ключом в выводе Host попадали в отчёт.
 */
object SecretScrubber {
    private val SECRET_KEYS =
        "(?:token|access_?token|refresh_?token|api_?key|apikey|secret|password|passwd|authorization|cookie|session|credential|private_?key)"

    private val RULES: List<Pair<Regex, String>> = listOf(
        Regex("""(?i)([?&](?:token|auth|access_token|key)=)[^&\s"']+""") to "$1REDACTED",
        Regex("""(?i)token=[a-zA-Z0-9_\-.]+""") to "token=REDACTED",
        Regex("""(?i)\bBearer\s+[A-Za-z0-9_\-.~+/=]+""") to "Bearer REDACTED",
        Regex("""(?i)\b(authorization|x-api-key|cookie|set-cookie)\s*:\s*[^\r\n]+""") to "$1: REDACTED",
        Regex("""(?i)("[A-Za-z0-9_\-]*$SECRET_KEYS[A-Za-z0-9_\-]*"\s*:\s*)"[^"]*"""") to "$1\"REDACTED\"",
        // Переменные окружения и строки YAML/INI-конфигурации (регистронезависимо):
        // DEEPSEEK_API_KEY=…, GITHUB_TOKEN: …, apiKey: …, accessToken: …, password: …
        Regex(
            """(?i)\b((?:[A-Za-z][A-Za-z0-9_\-]*)?(?:api[_\-]?key|apikey|secret|password|passwd|private[_\-]?key|credentials?)|(?:(?:[A-Za-z][A-Za-z0-9_\-]*[_\-])?(?:access|refresh|auth|bearer|id|session|api|github|gitlab|openai|deepseek|hf|npm|client|bot|user|oauth)[_\-]?)?token)(\s*[=:]\s*)(?!REDACTED\b)(?:"[^"\r\n]*"|'[^'\r\n]*'|[^\s"',;]+)""",
        ) to "$1$2REDACTED",
        Regex("""(?i)\b(dsh-web-session|session|sid)=[^;\s"']+""") to "$1=REDACTED",
        // Пароль или токен в адресе: `fatal: unable to access 'https://user:ghp_…@github.com/…'` (git печатает его при ошибке).
        Regex("""(?i)\b([a-z][a-z0-9+.\-]*://[^/\s:@'"]+:)[^/\s@'"]+@""") to "$1REDACTED@",
        Regex("""(?i)(_authToken\s*=\s*)[^\s"']+""") to "$1REDACTED",
        Regex("""\bsk-[A-Za-z0-9_\-]{8,}""") to "sk-REDACTED",
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}""") to "gh_REDACTED",
        Regex("""\bgithub_pat_[A-Za-z0-9_]{20,}""") to "github_pat_REDACTED",
        Regex("""\bglpat-[A-Za-z0-9_\-]{12,}""") to "glpat_REDACTED",
        Regex("""\bhf_[A-Za-z0-9]{16,}""") to "hf_REDACTED",
        Regex("""\bnpm_[A-Za-z0-9]{16,}""") to "npm_REDACTED",
        Regex("""\bAKIA[0-9A-Z]{16}\b""") to "AKIA_REDACTED",
        Regex("""\bAIza[0-9A-Za-z_\-]{30,}""") to "AIza_REDACTED",
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?(?:-----END [A-Z0-9 ]*PRIVATE KEY-----|$)""") to "PRIVATE_KEY_REDACTED",
    )

    /** Текст без секретов. */
    fun scrub(text: String): String = RULES.fold(text) { acc, (pattern, replacement) -> pattern.replace(acc, replacement) }
}
