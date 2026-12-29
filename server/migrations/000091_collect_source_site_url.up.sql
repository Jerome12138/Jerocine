-- 000091 采集源补站点网址（2026-12-29；同日复核后改成「源站官网」，不再用 API 主机根）:
-- 后台点名称跳转用。取值均为 2026-12-29 实测能打开、标题对得上的源站官网
-- （最大源 api.zuidapi.com 根页会自动跳百度 → 改站点自述的资源站域名 zuida.xyz；
--   www.zuidazy.com 走 Cloudflare 质询、脚本拿不到 200，故不用）。
-- src_db / src_kk 两个源站域名已挂（HTTP 503 停放 / TLS reset），不填。
UPDATE collect_source SET site_url = 'https://360zy.com/'             WHERE id = 'src_360';
UPDATE collect_source SET site_url = 'https://www.bdzy.com/'          WHERE id = 'src_bd';
UPDATE collect_source SET site_url = 'https://bfzy.tv/'               WHERE id = 'src_bf';
UPDATE collect_source SET site_url = 'https://ffzy5.tv/'              WHERE id = 'src_ff';
UPDATE collect_source SET site_url = 'https://www.guangsuzy.com/'     WHERE id = 'src_gs';
UPDATE collect_source SET site_url = 'https://www.haohuaziyuan.com/'  WHERE id = 'src_hh';
UPDATE collect_source SET site_url = 'https://www.hongniuzy.com/'     WHERE id = 'src_hn';
UPDATE collect_source SET site_url = 'https://huyazy.com/'            WHERE id = 'src_huya';
UPDATE collect_source SET site_url = 'https://ikunzy.com/'            WHERE id = 'src_ikun';
UPDATE collect_source SET site_url = 'https://www.jisuzy.com/'        WHERE id = 'src_js';
UPDATE collect_source SET site_url = 'https://jinyingzy.com/'         WHERE id = 'src_jy';
UPDATE collect_source SET site_url = 'https://kuaichezy.com/'         WHERE id = 'src_kc';
UPDATE collect_source SET site_url = 'https://lzzyapi.com/'           WHERE id = 'src_lz';
UPDATE collect_source SET site_url = 'https://moduzy.com/'            WHERE id = 'src_md';
UPDATE collect_source SET site_url = 'https://okzyw.net/'             WHERE id = 'src_ok';
UPDATE collect_source SET site_url = 'https://www.ryzyw.com/'         WHERE id = 'src_ry';
UPDATE collect_source SET site_url = 'https://suboziyuan.net/'        WHERE id = 'src_sb';
UPDATE collect_source SET site_url = 'https://shandianzy.com/'        WHERE id = 'src_sd';
UPDATE collect_source SET site_url = 'https://suonizy.com/'           WHERE id = 'src_sn';
UPDATE collect_source SET site_url = 'https://www.taopianzy01.com/'   WHERE id = 'src_tp';
UPDATE collect_source SET site_url = 'https://dyttzyw.com/'           WHERE id = 'src_tt';
UPDATE collect_source SET site_url = 'https://tyyszy.com/'            WHERE id = 'src_ty';
UPDATE collect_source SET site_url = 'https://www.ukuzy.com/'         WHERE id = 'src_uk';
UPDATE collect_source SET site_url = 'https://www.wujinzy.net/'       WHERE id = 'src_wj';
UPDATE collect_source SET site_url = 'https://xgzy.tv/'               WHERE id = 'src_xg';
UPDATE collect_source SET site_url = 'https://xinlangzy.com/'         WHERE id = 'src_xl';
UPDATE collect_source SET site_url = 'https://yayazy.net/'            WHERE id = 'src_yy';
UPDATE collect_source SET site_url = 'https://www.yzzy.tv/'           WHERE id = 'src_yz';
UPDATE collect_source SET site_url = 'https://zuida.xyz/'            WHERE id = 'src_zd';
