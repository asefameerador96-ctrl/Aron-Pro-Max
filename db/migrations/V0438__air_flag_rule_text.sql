-- V0438 (D-REPORTS-SRAIR-07): the description of the SR Efficiency flag rule says what the Summary and the unit sheets count. No value, default or bound changes.
SET lock_timeout = '5s';

UPDATE app.cfg_key SET updated_at = now(), description_en =
  'SR Efficiency (AIR): how late first calls, short average calls and calls outside the geo-fence count. min_days (the previous system): an SR is flagged on at least cfg.report.air_flag_min_days days of the period; the summary, division, territory and zone figures count SR-days with the issue divided by the working days. share_of_days: an SR is flagged on more than half of the days worked, at every level.'
 WHERE key = 'cfg.report.air_flag_rule';
