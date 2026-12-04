package com.podlets.tgproxy

object NativeProxy {
    init {
        System.loadLibrary("tgwsproxy")
    }

    external fun startProxy(host: String, port: Int, dcIps: String, secret: String, verbose: Int): Int

    external fun stopProxy(): Int

    external fun notifyNetworkChanged()

    external fun setPoolSize(size: Int)

    external fun setBufferSizeKb(kb: Int)

    external fun setCfProxyCacheDir(cacheDir: String)

    external fun setCfProxyConfig(enabled: Boolean, priority: Boolean, userDomain: String)

    external fun setCfWorkerDomains(domains: String)

    external fun setFakeTlsDomain(domain: String)

    external fun setDisableSecure(v: Boolean)

    external fun setForceTestDc(v: Boolean)

    external fun setProxyProtocol(v: Boolean)

    /** Returns the full secret with correct prefix (dd or ee+domain_hex) */
    external fun getSecretWithPrefix(): String?

    external fun getStats(): String?
}
