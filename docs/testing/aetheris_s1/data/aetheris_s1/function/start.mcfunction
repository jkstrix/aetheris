# Builds the test site 250 blocks up, above where you stand, and puts you on it. Run: /function aetheris_s1:start
execute positioned ~ 250 ~ run function aetheris_s1:build
execute positioned ~ 250 ~ run tp @s ~24 ~1 ~21 180 10
gamemode creative @s
time set 3000
weather clear
tellraw @s {"text":"Aetheris S1 test site built. Six stations, left to right. /function aetheris_s1:remove takes it away.","color":"gold"}
