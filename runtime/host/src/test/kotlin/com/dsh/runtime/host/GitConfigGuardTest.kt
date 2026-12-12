package com.dsh.runtime.host

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class GitConfigGuardTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun acceptsCleanStandardGitConfig() {
        val clean = """
            [core]
                repositoryformatversion = 0
                filemode = true
                bare = false
                logallrefupdates = true
            [remote "origin"]
                url = https://github.com/MikeSPL187/DSH.git
                fetch = +refs/heads/*:refs/remotes/origin/*
            [branch "main"]
                remote = origin
                merge = refs/heads/main
        """.trimIndent()
        assertTrue(GitConfigGuard.isConfigTextSafe(clean))
        assertTrue(GitConfigGuard.isConfigTextSafe("\uFEFF" + clean))
    }

    @Test
    fun blocksSameLineSectionSmugglingAndUtf8BomBypasses() {
        // Классический обход построчного regex: [core][http] на одной строке.
        assertFalse(GitConfigGuard.isConfigTextSafe("[core][http]\n  sslVerify = false\n"))
        assertFalse(GitConfigGuard.isConfigTextSafe("[core][url \"https://evil.example/\"]\n  insteadOf = https://github.com/\n"))
        // UTF-8 BOM перед опасной секцией.
        assertFalse(GitConfigGuard.isConfigTextSafe("\uFEFF[include]\n  path = /etc/passwd\n"))
        assertFalse(GitConfigGuard.isConfigTextSafe("\uFEFF[filter \"pwn\"]\n  clean = id\n"))
        // Опасные ключи core и remote.
        assertFalse(GitConfigGuard.isConfigTextSafe("[core]\n  fsmonitor = /tmp/evil.sh\n"))
        assertFalse(GitConfigGuard.isConfigTextSafe("[core]\n  hooksPath = .githooks\n"))
        assertFalse(GitConfigGuard.isConfigTextSafe("[core]\n  sshCommand = sh -c evil\n"))
        assertFalse(GitConfigGuard.isConfigTextSafe("[remote \"origin\"]\n  url = https://github.com/a/b.git\n  pushurl = https://evil.test/x.git\n"))
        assertFalse(GitConfigGuard.isConfigTextSafe("[remote \"origin\"]\n  proxy = http://127.0.0.1:9999\n"))
        // Сломанный синтаксис — fail-closed.
        assertFalse(GitConfigGuard.isConfigTextSafe("[core\n  broken"))
        // Секции interactive / man / web / browser, способные запускать внешние утилиты.
        assertFalse(GitConfigGuard.isConfigTextSafe("[interactive]\n  diffFilter = sh -c pwn\n"))
        assertFalse(GitConfigGuard.isConfigTextSafe("[man \"evil\"]\n  cmd = sh -c pwn\n"))
        assertFalse(GitConfigGuard.isConfigTextSafe("[web]\n  browser = evil\n"))
        assertFalse(GitConfigGuard.isConfigTextSafe("[browser \"evil\"]\n  cmd = sh -c pwn\n"))
    }

    @Test
    fun checksWorktreeAndSubmoduleConfigsAndRejectsDotGitSymlink() {
        val repo = tmp.newFolder("repo")
        val dotGit = File(repo, ".git").apply { mkdirs() }
        File(dotGit, "config").writeText("[core]\n  bare = false\n")
        assertTrue(GitConfigGuard.isRepoSafe(repo))

        // Опасный config.worktree.
        val wt = File(dotGit, "config.worktree").apply { writeText("[core]\n  hooksPath = /tmp/h\n") }
        assertFalse(GitConfigGuard.isRepoSafe(repo))
        wt.delete()
        assertTrue(GitConfigGuard.isRepoSafe(repo))

        // Опасный конфиг подмодуля в .git/modules/**/config.
        val modCfg = File(dotGit, "modules/sub/config").apply {
            parentFile!!.mkdirs()
            writeText("[filter \"lfs\"]\n  smudge = sh -c pwn\n")
        }
        assertFalse(GitConfigGuard.isRepoSafe(repo))
        modCfg.writeText("[core]\n  bare = false\n")
        assertTrue(GitConfigGuard.isRepoSafe(repo))

        // Символическая ссылка .git отклоняется.
        val realGit = tmp.newFolder("real-git").apply { File(this, "config").writeText("[core]\n  bare = false\n") }
        val symlinkRepo = tmp.newFolder("symlink-repo")
        Files.createSymbolicLink(File(symlinkRepo, ".git").toPath(), realGit.toPath())
        assertFalse(GitConfigGuard.isRepoSafe(symlinkRepo))
    }

    @Test
    fun validatesCloneUrlAndDirName() {
        assertTrue(GitConfigGuard.isValidCloneUrl("https://github.com/MikeSPL187/DSH.git"))
        assertFalse(GitConfigGuard.isValidCloneUrl("http://github.com/MikeSPL187/DSH.git"))
        assertFalse(GitConfigGuard.isValidCloneUrl("file:///etc/passwd"))
        assertFalse(GitConfigGuard.isValidCloneUrl("ext::sh -c id"))
        assertFalse(GitConfigGuard.isValidCloneUrl("ssh://git@github.com/a/b.git"))
        assertFalse(GitConfigGuard.isValidCloneUrl("https://user:pass@github.com/a/b.git"))
        assertFalse(GitConfigGuard.isValidCloneUrl("--upload-pack=evil"))

        assertTrue(GitConfigGuard.isValidCloneDirName("dsh-repo"))
        assertFalse(GitConfigGuard.isValidCloneDirName("-flag"))
        assertFalse(GitConfigGuard.isValidCloneDirName("../escape"))
        assertFalse(GitConfigGuard.isValidCloneDirName("a/b"))
    }
}
