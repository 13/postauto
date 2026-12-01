# Glance creates ActionCallback classes by reflection (actionRunCallback<T>()).
-keep class * implements androidx.glance.appwidget.action.ActionCallback { <init>(); }
