Иконки приложения «Хабаровск» из оригинального логотипа Khabara.Ru

Скопируйте папки mipmap-* из app/src/main/res/ в одноимённую папку
вашего Android-проекта (объедините содержимое).

Внутри тега <application> файла app/src/main/AndroidManifest.xml
добавьте атрибуты:
android:icon="@mipmap/ic_launcher"
android:roundIcon="@mipmap/ic_launcher_round"

Затем сохраните изменения и запустите новую сборку APK.
В архиве есть обычные иконки для разных плотностей, adaptive icons
для Android 8.0+ и копия оригинального логотипа.
