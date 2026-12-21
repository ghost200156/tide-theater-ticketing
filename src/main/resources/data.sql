INSERT IGNORE INTO show_session VALUES
(1,'潮声来信','戏剧','潮汐剧场 · 主剧场','一封迟到了二十年的信，在退潮时抵达。三位演员、现场拟音和一面会呼吸的幕布，把海边小城的告别与重逢带到你的座位前。','letter', UTC_TIMESTAMP() + INTERVAL 21 DAY, UTC_TIMESTAMP() - INTERVAL 1 DAY, UTC_TIMESTAMP() + INTERVAL 20 DAY),
(2,'在海风里听爵士','音乐','潮汐剧场 · 黑匣子','在海风与低音提琴之间留出一段空白。四人乐队带来一场由即兴与海洋共同写成的夜间现场。','jazz', UTC_TIMESTAMP() + INTERVAL 25 DAY, UTC_TIMESTAMP() - INTERVAL 1 DAY, UTC_TIMESTAMP() + INTERVAL 24 DAY),
(3,'候潮的人','舞蹈','潮汐剧场 · 主剧场','身体沿潮线起落，等待成为一场关于时间的舞蹈。','dance', UTC_TIMESTAMP() + INTERVAL 32 DAY, UTC_TIMESTAMP() + INTERVAL 7 DAY, UTC_TIMESTAMP() + INTERVAL 31 DAY),
(4,'把一整片海装进口袋','工作坊','潮汐剧场 · 排练厅','用纸、墨与一双手制作一册自己的潮汐地图。材料由剧场提供。','paper', UTC_TIMESTAMP() + INTERVAL 35 DAY, UTC_TIMESTAMP() - INTERVAL 1 DAY, UTC_TIMESTAMP() + INTERVAL 34 DAY);

INSERT IGNORE INTO ticket_tier VALUES
(11,1,'观演票',68,60,60),(12,1,'学生票',38,20,20),
(21,2,'夜场通票',88,45,45),(31,3,'观演票',58,40,40),(41,4,'材料与席位',42,12,12);
