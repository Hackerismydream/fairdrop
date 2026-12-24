package com.fairdrop.bench;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 压测初始化的配置，前缀 fairdrop.bench，只在 bench profile 下有人读。见 docs/benchmark.md 的「压测和切主演练的结果」。
 *
 * @param seedUsers      启动后准备多少个压测用户（手机号 170 开头，已实名）并给每人签一个 token；0 表示不准备
 * @param tokenFile      token 写到哪个文件（每行 userId,token），相对路径按应用的工作目录算
 * @param adminTokenFile 管理员 token 写到哪个文件，压测客户端用它建发售、截止、查开抽前检查
 */
@ConfigurationProperties(prefix = "fairdrop.bench")
public record BenchProperties(int seedUsers, String tokenFile, String adminTokenFile) {

    public BenchProperties {
        if (tokenFile == null || tokenFile.isBlank()) {
            tokenFile = "bench/out/tokens.csv";
        }
        if (adminTokenFile == null || adminTokenFile.isBlank()) {
            adminTokenFile = "bench/out/admin.token";
        }
    }
}
