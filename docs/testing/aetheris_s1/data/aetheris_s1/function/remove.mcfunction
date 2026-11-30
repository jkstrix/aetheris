# Takes the test site away. Stand on it (or under it) and run: /function aetheris_s1:remove
kill @e[tag=aetheris_s1]
execute positioned ~ 250 ~ align xyz run fill ~-24 ~-2 ~-21 ~23 ~9 ~2 air
tellraw @s {"text":"If part of the site is left, stand where /function aetheris_s1:start put you and run remove again.","color":"gray"}
