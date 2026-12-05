package cn.dsh.kebiao.checkin;

/** 平安打卡客户端级公共协议常量（与服务端网关签名规范配套） */
public final class CheckinSecrets {

    public static final String BASIC =
            "Basic Zmx5U291cmNlOkZseVNvdXJjZV9TREVLT0ZTSURGODIzMjlGOHNkODcyM2RTODdEQVM=";

    public static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36";

    private CheckinSecrets() {}
}

