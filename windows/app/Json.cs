using System.Web.Script.Serialization;

namespace ContinuityBridge
{
    /// <summary>JSON для .NET Framework. В острівці (.NET 10) цей файл має свою заміну, решта коду спільна.</summary>
    public static class Json
    {
        public static string Write(object value)
        {
            return new JavaScriptSerializer { MaxJsonLength = int.MaxValue }.Serialize(value);
        }

        /// <summary>Зіпсований текст дає ArgumentException або InvalidOperationException.</summary>
        public static T Read<T>(string text)
        {
            return new JavaScriptSerializer().Deserialize<T>(text);
        }
    }
}
