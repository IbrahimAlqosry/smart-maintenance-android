// Every word the SDK shows the user: the "Get help" screen, the screen-sharing banner and the permission names.
// English, Arabic, Spanish and French are built in; the app picks its own language and may replace any text.
package io.github.ibrahimalqosry.smartmaintenance

import java.util.Locale

/**
 * ```kotlin
 * SmTexts.use("ar")                                                   // the app's language, e.g. after the user picks it
 * SmTexts.use(SmTexts.forLanguage("fr").copy(bannerControl = "…"))    // or your own wording for any text
 * ```
 * Without a call the phone's language is used when it is one of [LANGUAGES], otherwise English.
 */
data class SmTexts(
    val language: String = "en",
    // The screen-sharing banner
    val bannerWatching: String = "Support can see this app",
    val bannerControl: String = "Support can see and control this app",
    val bannerShort: String = "Support",
    val stop: String = "Stop",
    /** The bar while a session runs without screen sharing, and the two buttons while sharing. */
    val bannerSession: String = "A support session is running",
    val stopSharing: String = "Stop sharing",
    val endSession: String = "End session",
    // The "Get help" screen
    val getHelp: String = "Get help",
    val unavailable: String = "Help isn’t available right now.",
    val askTitle: String = "Get help from support",
    val askText: String = "Choose what support may do. You can stop at any time.",
    val howLong: String = "For how long",
    /** %d is the number of minutes. */
    val minutes: String = "%d min",
    val ask: String = "Ask for help",
    val asking: String = "Asking…",
    val codeTitle: String = "Read this code to support",
    val codeText: String = "It works once, for 10 minutes. Waiting for support…",
    val support: String = "Support",
    /** %s is the support person's name. */
    val wantsToHelp: String = "%s from support wants to help",
    /** %d is the number of minutes. */
    val onlyWhatYouAllow: String = "They may do only what you allow, for %d minutes:",
    val allow: String = "Allow",
    val allowing: String = "Allowing…",
    /** %s is the support person's name. */
    val helping: String = "%s is helping",
    /** %s is the time, like 14:30. */
    val until: String = "Until %s",
    val stopNow: String = "Stop now",
    val ended: String = "Help ended",
    val timeOver: String = "The time you allowed is over.",
    val noLonger: String = "Support can no longer do anything in the app.",
    val close: String = "Close",
    val tryAgain: String = "Something went wrong. Try again.",
    // Asking before a change to the app's data (%s is the table, %d how many rows)
    val changeTitle: String = "Support wants to change data in this app",
    val changeAllow: String = "Allow this change",
    val changeRefuse: String = "Don’t allow",
    val changeRow: String = "Change a row in %s",
    val addRow: String = "Add a row to %s",
    val deleteRow: String = "Delete a row from %s",
    val changeRows: String = "Change %d rows in %s",
    val deleteRows: String = "Delete %d rows from %s",
    val emptyTable: String = "Delete every row of %s",
    val runSql: String = "Run this database command:",
    val backupTaken: String = "A backup of the data was taken first.",
    val permissions: String = "What support may do",
    val permissionsHint: String = "Turn any of these on or off while they help.",
    /** What the user allows, by scope (health.read, screen.control…). */
    val scopes: Map<String, String> = SM_SCOPE_TEXT,
) {
    /** The words for a permission, or the scope itself if unknown. */
    fun scope(scope: String): String = scopes[scope] ?: SM_SCOPE_TEXT[scope] ?: scope

    /** Right to left (Arabic): the SDK's screens are laid out from the right. */
    val rtl: Boolean get() = language in setOf("ar", "fa", "he", "ur")

    companion object {
        /** Languages built in. Any other: start from English with `forLanguage("en").copy(...)`. */
        @JvmField val LANGUAGES = listOf("en", "ar", "es", "fr")

        @Volatile private var chosen: SmTexts? = null

        /** What the SDK shows now. */
        @JvmStatic val current: SmTexts get() = chosen ?: forLanguage(Locale.getDefault().language)

        /** Use the app's language (en, ar, es, fr; others fall back to English). The banner and screens change at once. */
        @JvmStatic fun use(language: String) { chosen = forLanguage(language); listeners.forEach { it() } }

        /** Use your own texts. */
        @JvmStatic fun use(texts: SmTexts) { chosen = texts; listeners.forEach { it() } }

        private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
        /** For the SDK's own views: called when the texts change. */
        @JvmStatic fun onChange(l: () -> Unit) { listeners.add(l) }

        @JvmStatic fun forLanguage(language: String): SmTexts = when (language.lowercase().take(2)) {
            "ar" -> AR
            "es" -> ES
            "fr" -> FR
            else -> SmTexts()
        }

        private val AR = SmTexts(
            language = "ar",
            changeTitle = "الدعم يريد تغيير بيانات في هذا التطبيق",
            changeAllow = "السماح بهذا التغيير",
            changeRefuse = "عدم السماح",
            changeRow = "تغيير صف في %s",
            addRow = "إضافة صف إلى %s",
            deleteRow = "حذف صف من %s",
            changeRows = "تغيير %d صفوف في %s",
            deleteRows = "حذف %d صفوف من %s",
            emptyTable = "حذف كل صفوف %s",
            runSql = "تشغيل أمر قاعدة البيانات هذا:",
            backupTaken = "أُخذت نسخة احتياطية من البيانات أولاً.",
            permissions = "ما يمكن للدعم فعله",
            permissionsHint = "شغّل أو أوقف أيًا منها أثناء المساعدة.",
            bannerWatching = "الدعم يرى هذا التطبيق",
            bannerControl = "الدعم يرى هذا التطبيق ويتحكم فيه",
            bannerShort = "الدعم",
            stop = "إيقاف",
            bannerSession = "جلسة دعم قيد التشغيل",
            stopSharing = "إيقاف المشاركة",
            endSession = "إنهاء الجلسة",
            getHelp = "طلب المساعدة",
            unavailable = "المساعدة غير متاحة الآن.",
            askTitle = "اطلب المساعدة من الدعم",
            askText = "اختر ما يمكن للدعم فعله. يمكنك الإيقاف في أي وقت.",
            howLong = "المدة",
            minutes = "%d دقيقة",
            ask = "اطلب المساعدة",
            asking = "جارٍ الطلب…",
            codeTitle = "اقرأ هذا الرمز للدعم",
            codeText = "يعمل مرة واحدة لمدة 10 دقائق. في انتظار الدعم…",
            support = "الدعم",
            wantsToHelp = "%s من الدعم يريد المساعدة",
            onlyWhatYouAllow = "يمكنه فعل ما تسمح به فقط، لمدة %d دقيقة:",
            allow = "سماح",
            allowing = "جارٍ السماح…",
            helping = "%s يساعدك الآن",
            until = "حتى %s",
            stopNow = "إيقاف الآن",
            ended = "انتهت المساعدة",
            timeOver = "انتهى الوقت الذي سمحت به.",
            noLonger = "لم يعد بإمكان الدعم فعل أي شيء في التطبيق.",
            close = "إغلاق",
            tryAgain = "حدث خطأ. حاول مرة أخرى.",
            scopes = mapOf(
                "health.read" to "رؤية حالة التطبيق (الإصدار والتخزين وقائمة الانتظار)",
                "logs.read" to "قراءة سجلات التطبيق الأخيرة",
                "db.read" to "الاطلاع على بيانات التطبيق على هذا الجهاز (قراءة فقط)",
                "db.write" to "تغيير البيانات في هذا التطبيق نيابةً عني (تؤخذ نسخة احتياطية أولاً)",
                "backup.create" to "أخذ نسخة احتياطية من البيانات المحلية",
                "sync.retry" to "إعادة إرسال المستندات المتوقفة",
                "repair.execute" to "تشغيل إصلاح معتمد",
                "screen.view" to "رؤية شاشة هذا التطبيق (كلمات المرور تبقى مخفية)",
                "screen.control" to "النقر والكتابة في هذا التطبيق نيابةً عني",
            ),
        )

        private val ES = SmTexts(
            language = "es",
            changeTitle = "Soporte quiere cambiar datos de esta app",
            changeAllow = "Permitir este cambio",
            changeRefuse = "No permitir",
            changeRow = "Cambiar una fila de %s",
            addRow = "Añadir una fila a %s",
            deleteRow = "Borrar una fila de %s",
            changeRows = "Cambiar %d filas de %s",
            deleteRows = "Borrar %d filas de %s",
            emptyTable = "Borrar todas las filas de %s",
            runSql = "Ejecutar este comando de base de datos:",
            backupTaken = "Antes se hizo una copia de seguridad de los datos.",
            permissions = "Lo que soporte puede hacer",
            permissionsHint = "Activa o desactiva cualquiera mientras te ayudan.",
            bannerWatching = "Soporte puede ver esta app",
            bannerControl = "Soporte puede ver y controlar esta app",
            bannerShort = "Soporte",
            stop = "Detener",
            bannerSession = "Hay una sesión de soporte en curso",
            stopSharing = "Dejar de compartir",
            endSession = "Terminar sesión",
            getHelp = "Obtener ayuda",
            unavailable = "La ayuda no está disponible ahora.",
            askTitle = "Pedir ayuda a soporte",
            askText = "Elige qué puede hacer soporte. Puedes detenerlo cuando quieras.",
            howLong = "Durante cuánto tiempo",
            minutes = "%d min",
            ask = "Pedir ayuda",
            asking = "Pidiendo…",
            codeTitle = "Dicta este código a soporte",
            codeText = "Sirve una vez, durante 10 minutos. Esperando a soporte…",
            support = "Soporte",
            wantsToHelp = "%s de soporte quiere ayudarte",
            onlyWhatYouAllow = "Solo podrá hacer lo que permitas, durante %d minutos:",
            allow = "Permitir",
            allowing = "Permitiendo…",
            helping = "%s te está ayudando",
            until = "Hasta las %s",
            stopNow = "Detener ahora",
            ended = "La ayuda terminó",
            timeOver = "Se acabó el tiempo que permitiste.",
            noLonger = "Soporte ya no puede hacer nada en la app.",
            close = "Cerrar",
            tryAgain = "Algo salió mal. Inténtalo de nuevo.",
            scopes = mapOf(
                "health.read" to "Ver el estado de la app (versión, almacenamiento, cola)",
                "logs.read" to "Leer los registros recientes de la app",
                "db.read" to "Ver los datos de esta app en este dispositivo (solo lectura)",
                "db.write" to "Cambiar datos en esta app por mí (antes se hace una copia)",
                "backup.create" to "Hacer una copia de los datos locales",
                "sync.retry" to "Volver a enviar documentos atascados",
                "repair.execute" to "Ejecutar una reparación aprobada",
                "screen.view" to "Ver la pantalla de esta app (las contraseñas siguen ocultas)",
                "screen.control" to "Tocar y escribir en esta app por mí",
            ),
        )

        private val FR = SmTexts(
            language = "fr",
            changeTitle = "Le support veut modifier des données de cette app",
            changeAllow = "Autoriser cette modification",
            changeRefuse = "Ne pas autoriser",
            changeRow = "Modifier une ligne de %s",
            addRow = "Ajouter une ligne à %s",
            deleteRow = "Supprimer une ligne de %s",
            changeRows = "Modifier %d lignes de %s",
            deleteRows = "Supprimer %d lignes de %s",
            emptyTable = "Supprimer toutes les lignes de %s",
            runSql = "Exécuter cette commande de base de données :",
            backupTaken = "Une sauvegarde des données a été faite avant.",
            permissions = "Ce que le support peut faire",
            permissionsHint = "Activez ou désactivez chacune pendant l’aide.",
            bannerWatching = "Le support voit cette app",
            bannerControl = "Le support voit et contrôle cette app",
            bannerShort = "Support",
            stop = "Arrêter",
            bannerSession = "Une session d’assistance est en cours",
            stopSharing = "Arrêter le partage",
            endSession = "Terminer la session",
            getHelp = "Obtenir de l’aide",
            unavailable = "L’aide n’est pas disponible pour le moment.",
            askTitle = "Demander de l’aide au support",
            askText = "Choisissez ce que le support peut faire. Vous pouvez arrêter à tout moment.",
            howLong = "Pendant combien de temps",
            minutes = "%d min",
            ask = "Demander de l’aide",
            asking = "Demande en cours…",
            codeTitle = "Lisez ce code au support",
            codeText = "Il fonctionne une fois, pendant 10 minutes. En attente du support…",
            support = "Support",
            wantsToHelp = "%s du support souhaite vous aider",
            onlyWhatYouAllow = "Il ne pourra faire que ce que vous autorisez, pendant %d minutes :",
            allow = "Autoriser",
            allowing = "Autorisation…",
            helping = "%s vous aide",
            until = "Jusqu’à %s",
            stopNow = "Arrêter maintenant",
            ended = "L’aide est terminée",
            timeOver = "Le temps autorisé est écoulé.",
            noLonger = "Le support ne peut plus rien faire dans l’app.",
            close = "Fermer",
            tryAgain = "Une erreur s’est produite. Réessayez.",
            scopes = mapOf(
                "health.read" to "Voir l’état de l’app (version, stockage, file d’attente)",
                "logs.read" to "Lire les journaux récents de l’app",
                "db.read" to "Voir les données de cette app sur cet appareil (lecture seule)",
                "db.write" to "Modifier les données de cette app pour moi (une copie est faite avant)",
                "backup.create" to "Faire une copie des données locales",
                "sync.retry" to "Renvoyer les documents bloqués",
                "repair.execute" to "Lancer une réparation approuvée",
                "screen.view" to "Voir l’écran de cette app (les mots de passe restent cachés)",
                "screen.control" to "Toucher et écrire dans cette app pour moi",
            ),
        )
    }
}
